package dev.manish.dishpatch.shared.persistence;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.postgresql.PGProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/**
 * Receives what {@link LiveUpdates} sends, on the PostgreSQL driver's own notification API. One
 * virtual thread holds one connection for it, outside the pool, because a pooled connection would
 * be lost to requests for good. It connects when the first screen asks for live updates, so an
 * instance nobody watches, such as a worker, holds none.
 *
 * <p>A message sent while the connection is down is gone, so the receiver is told when it breaks
 * and has to catch up from the database.
 */
@Component
public class LiveUpdatesListener implements DisposableBean {

  private static final Logger LOG = LoggerFactory.getLogger(LiveUpdatesListener.class);

  /** The name of {@link LiveUpdates#CHANNEL}, which {@code LISTEN} cannot take as a parameter. */
  private static final String LISTEN = "LISTEN live_updates";

  /** How long one wait for messages lasts before the connection is checked. */
  private static final Duration WAIT = Duration.ofSeconds(10);

  private static final int CONNECT_TIMEOUT_SECONDS = 5;
  private static final int CHECK_TIMEOUT_SECONDS = 5;

  /** The pause after a broken connection, doubled up to {@link #LONGEST_PAUSE}. */
  private static final Duration FIRST_PAUSE = Duration.ofSeconds(1);

  private static final Duration LONGEST_PAUSE = Duration.ofSeconds(30);

  private final JdbcConnectionDetails database;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition changed = lock.newCondition();
  private boolean connected;
  private boolean stopped;
  private Thread thread;

  /**
   * Creates the listener without connecting it.
   *
   * @param database the application's own login and database
   */
  LiveUpdatesListener(JdbcConnectionDetails database) {
    this.database = database;
  }

  /**
   * Passes every message on from now on. The first call connects; later calls only wait until the
   * connection is up.
   *
   * @param receiver what gets the messages, always the same one
   * @param timeout how long to wait for the connection
   * @return whether messages are arriving
   */
  public boolean listen(Receiver receiver, Duration timeout) {
    Objects.requireNonNull(receiver, "receiver");
    long left = timeout.toNanos();
    lock.lock();
    try {
      if (thread == null && !stopped) {
        thread = Thread.ofVirtual().name("live-updates").start(() -> run(receiver));
      }
      while (!connected && !stopped && left > 0) {
        left = changed.awaitNanos(left);
      }
      return connected && !stopped;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } finally {
      lock.unlock();
    }
  }

  /** Closes the connection. Interrupting a virtual thread closes the socket it waits on. */
  @Override
  public void destroy() {
    lock.lock();
    try {
      stopped = true;
      changed.signalAll();
      if (thread != null) {
        thread.interrupt();
      }
    } finally {
      lock.unlock();
    }
  }

  private void run(Receiver receiver) {
    Duration pause = FIRST_PAUSE;
    while (!isStopped()) {
      try (Connection connection = connect();
          Statement statement = connection.createStatement()) {
        statement.execute(LISTEN);
        setConnected(true);
        pause = FIRST_PAUSE;
        LOG.info("Listening for live updates");
        receive(connection, receiver);
      } catch (SQLException broken) {
        if (isStopped()) {
          return;
        }
        LOG.atWarn()
            .setCause(broken)
            .addKeyValue("retryInMs", pause.toMillis())
            .log("Live updates stopped; connecting again");
      }
      setConnected(false);
      receiver.interrupted();
      if (!sleep(pause)) {
        return;
      }
      pause =
          pause.multipliedBy(2).compareTo(LONGEST_PAUSE) > 0
              ? LONGEST_PAUSE
              : pause.multipliedBy(2);
    }
  }

  private void receive(Connection connection, Receiver receiver) throws SQLException {
    PGConnection postgres = connection.unwrap(PGConnection.class);
    while (!isStopped()) {
      PGNotification[] notifications = postgres.getNotifications((int) WAIT.toMillis());
      if (notifications == null || notifications.length == 0) {
        // Silence can also mean a connection that died without a word.
        if (!connection.isValid(CHECK_TIMEOUT_SECONDS)) {
          throw new SQLException("The live updates connection no longer answers");
        }
        continue;
      }
      for (PGNotification notification : notifications) {
        deliver(receiver, notification.getParameter());
      }
    }
  }

  /** One message the receiver cannot handle is skipped, so it never ends the listening. */
  private static void deliver(Receiver receiver, String message) {
    try {
      receiver.received(message);
    } catch (RuntimeException failed) {
      LOG.error("Skipped a live update that could not be handled", failed);
    }
  }

  private Connection connect() throws SQLException {
    Properties settings = new Properties();
    PGProperty.USER.set(settings, database.getUsername());
    PGProperty.PASSWORD.set(settings, database.getPassword());
    PGProperty.APPLICATION_NAME.set(settings, "dishpatch-live-updates");
    PGProperty.CONNECT_TIMEOUT.set(settings, CONNECT_TIMEOUT_SECONDS);
    PGProperty.TCP_KEEP_ALIVE.set(settings, true);
    return DriverManager.getConnection(database.getJdbcUrl(), settings);
  }

  private boolean isStopped() {
    lock.lock();
    try {
      return stopped;
    } finally {
      lock.unlock();
    }
  }

  private void setConnected(boolean now) {
    lock.lock();
    try {
      connected = now;
      changed.signalAll();
    } finally {
      lock.unlock();
    }
  }

  private static boolean sleep(Duration pause) {
    try {
      Thread.sleep(pause);
      return true;
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** What gets the messages. Both methods run on the listener's thread, so they return quickly. */
  public interface Receiver {

    /**
     * One message, in the order the transactions committed.
     *
     * @param message what was sent
     */
    void received(String message);

    /** The connection broke, so messages may have been missed. */
    void interrupted();
  }
}

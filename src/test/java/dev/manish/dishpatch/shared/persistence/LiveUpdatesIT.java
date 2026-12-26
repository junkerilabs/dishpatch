package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Live updates reach every instance over PostgreSQL (KAN-107). Two listeners, each with its own
 * connection, stand in for two instances.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LiveUpdatesIT {

  private static final Duration CONNECT = Duration.ofSeconds(20);

  @Autowired private LiveUpdates updates;
  @Autowired private JdbcConnectionDetails database;
  @Autowired private TransactionTemplate transactions;
  @Autowired private JdbcClient jdbc;

  private final Received first = new Received();
  private final Received second = new Received();
  private LiveUpdatesListener firstInstance;
  private LiveUpdatesListener secondInstance;

  @BeforeEach
  void startTwoInstances() {
    firstInstance = new LiveUpdatesListener(database);
    secondInstance = new LiveUpdatesListener(database);
    assertThat(firstInstance.listen(first, CONNECT)).isTrue();
    assertThat(secondInstance.listen(second, CONNECT)).isTrue();
  }

  @AfterEach
  void stopBoth() {
    firstInstance.destroy();
    secondInstance.destroy();
  }

  @Test
  void committedUpdate_reachesBothInstances_andRolledBackOneNeither() {
    String rolledBack = "rolled back %s".formatted(UUID.randomUUID());
    String committed = "committed %s".formatted(UUID.randomUUID());

    transactions.executeWithoutResult(status -> {
      updates.send(rolledBack);
      status.setRollbackOnly();
    });
    transactions.executeWithoutResult(status -> updates.send(committed));

    // Updates arrive in commit order, so once the second is here the first never comes.
    await().until(() -> first.messages.contains(committed) && second.messages.contains(committed));
    assertThat(first.messages).doesNotContain(rolledBack);
    assertThat(second.messages).doesNotContain(rolledBack);
  }

  @Test
  void brokenConnection_isReported_andReplaced() {
    jdbc.sql(
            """
            SELECT pg_terminate_backend(pid)
              FROM pg_stat_activity
             WHERE application_name = 'dishpatch-live-updates' AND usename = current_user
            """)
        .query((row, number) -> row.getBoolean(1))
        .list();

    await().until(() -> first.interruptions.get() > 0);
    assertThat(firstInstance.listen(first, CONNECT)).isTrue();
    String after = "after %s".formatted(UUID.randomUUID());
    transactions.executeWithoutResult(status -> updates.send(after));

    await().until(() -> first.messages.contains(after));
  }

  @Test
  void messageTheReceiverFailsOn_isSkipped_andTheNextOneArrives() {
    String next = "next %s".formatted(UUID.randomUUID());

    transactions.executeWithoutResult(status -> {
      updates.send(Received.POISON);
      updates.send(next);
    });

    await().until(() -> first.messages.contains(next) && second.messages.contains(next));
    assertThat(first.interruptions).hasValue(0);
  }

  @Test
  void stoppedListener_getsNothingMore() {
    firstInstance.destroy();
    String message = "stopped %s".formatted(UUID.randomUUID());

    assertThat(firstInstance.listen(first, Duration.ZERO)).isFalse();
    transactions.executeWithoutResult(status -> updates.send(message));

    await().until(() -> second.messages.contains(message));
    assertThat(first.messages).doesNotContain(message);
  }

  @Test
  void send_needsTransaction_andMessageThatFits() {
    assertThatThrownBy(() -> updates.send("no transaction"))
        .isInstanceOf(IllegalTransactionStateException.class);
    String tooLong = "é".repeat(LiveUpdates.MAX_BYTES / 2 + 1);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> transactions.executeWithoutResult(status -> updates.send(tooLong)));
  }

  /** What one instance heard. */
  private static final class Received implements LiveUpdatesListener.Receiver {
    static final String POISON = "a message the receiver fails on";

    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final AtomicInteger interruptions = new AtomicInteger();

    @Override
    public void received(String message) {
      if (POISON.equals(message)) {
        throw new IllegalStateException("Simulated failure");
      }
      messages.add(message);
    }

    @Override
    public void interrupted() {
      interruptions.incrementAndGet();
    }
  }
}

package dev.manish.dishpatch.shared.persistence;

import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sends a short message to every running instance over PostgreSQL's {@code NOTIFY} (ADR 0005), for
 * screens that show changes as they happen. {@link LiveUpdatesListener} receives it.
 *
 * <p>The message goes out when the caller's transaction commits and never when it rolls back. It is
 * not stored: an instance that is not listening at that moment misses it, so use it only for hints
 * a reader can do without. Work that has to happen is a db-scheduler task (ADR 0013).
 *
 * <p>{@code NOTIFY} is PostgreSQL's own; standard SQL has nothing like it.
 */
@Component
public class LiveUpdates {

  /** The one channel; {@link LiveUpdatesListener} listens to the same name. */
  static final String CHANNEL = "live_updates";

  /** PostgreSQL refuses a payload of 8000 bytes or more. */
  static final int MAX_BYTES = 7999;

  private final JdbcClient jdbc;

  /**
   * Creates the sender.
   *
   * @param jdbc the application's JDBC client
   */
  LiveUpdates(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Sends a message to every instance once the current transaction commits.
   *
   * @param message the message, at most {@value #MAX_BYTES} bytes and without personal data
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void send(String message) {
    if (message.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      throw new IllegalArgumentException("A live update is at most %d bytes".formatted(MAX_BYTES));
    }
    jdbc.sql("SELECT pg_notify(:channel, :message)")
        .param("channel", CHANNEL)
        .param("message", message)
        .query((row, number) -> true)
        .single();
  }
}

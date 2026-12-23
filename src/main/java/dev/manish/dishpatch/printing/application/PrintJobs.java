package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.PrintFrame;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection.Replies;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;

/**
 * Sends one print job to one printer and follows it to an outcome. Each job gets a new ticket id.
 * While no printer confirms receiving the job, it is sent again with the same id, which is safe
 * because the printer never saw it; once received, it is never sent again, so nothing prints twice.
 *
 * <p>The call blocks until the job ends, up to {@code maxAttempts} acknowledgement timeouts and one
 * more for printing; callers run it on a background task, never on a request thread.
 */
@Service
@ConditionalOnBooleanProperty("dishpatch.printing.enabled")
public class PrintJobs {

  private static final Logger log = LoggerFactory.getLogger(PrintJobs.class);

  private final MqttPrinterConnection connection;
  private final PrintingSettings settings;
  private final MeterRegistry meters;
  private final Clock clock;

  // Bounded fan-out (KAN-286): at most this many jobs wait on printers at once across all
  // tasks, so a burst of orders cannot flood the broker or the waiting-reply map. Virtual
  // threads make waiting cheap; the semaphore is the limit, not the thread count.
  private static final int MAX_CONCURRENT_JOBS = 8;
  private final Semaphore permits = new Semaphore(MAX_CONCURRENT_JOBS);

  /** Creates the service with the system clock. */
  @Autowired
  PrintJobs(MqttPrinterConnection connection, PrintingSettings settings, MeterRegistry meters) {
    this(connection, settings, meters, Clock.systemUTC());
  }

  /** Creates the service with a clock that tests control. */
  PrintJobs(
      MqttPrinterConnection connection,
      PrintingSettings settings,
      MeterRegistry meters,
      Clock clock) {
    this.connection = connection;
    this.settings = settings;
    this.meters = meters;
    this.clock = clock;
  }

  /**
   * Prints a document on the printer that listens on {@code commandTopic}.
   *
   * @return how the job ended
   * @throws dev.manish.dishpatch.shared.error.DomainException when the document is too large for
   *     one frame; nothing is sent then
   */
  public PrintOutcome print(String commandTopic, byte[] escPos) {
    return print(commandTopic, UUID.randomUUID().toString(), escPos);
  }

  /**
   * Sends a document with a ticket id of the caller's choosing (KAN-271). The printer prints a
   * ticket id only once, so a copy sent again after a crash, with its saved id, is not printed
   * twice; the printer answers that it discarded it.
   *
   * @param commandTopic the printer's command topic
   * @param ticketId printable ASCII, at most 64 characters
   * @param escPos the document
   * @return how it ended
   */
  public PrintOutcome print(String commandTopic, String ticketId, byte[] escPos) {
    byte[] frame = PrintFrame.job(ticketId, settings.replyTopic(), escPos);
    PrintOutcome outcome;
    try {
      permits.acquire();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return PrintOutcome.NOT_RECEIVED;
    }
    try (Replies replies = connection.expect(ticketId)) {
      outcome = send(commandTopic, frame, replies);
    } finally {
      permits.release();
    }
    meters
        .counter("dishpatch.printing.jobs", "outcome", outcome.name().toLowerCase(Locale.ROOT))
        .increment();
    log.info("Print job {} to {} ended: {}", ticketId, commandTopic, outcome);
    return outcome;
  }

  /** Publishes until the printer confirms receipt, then waits for the job's end. */
  private PrintOutcome send(String commandTopic, byte[] frame, Replies replies) {
    for (int attempt = 1; attempt <= settings.maxAttempts(); attempt++) {
      if (!connection.publish(commandTopic, frame)) {
        continue;
      }
      Optional<PrinterMessage> reply = replies.next(settings.ackTimeout());
      if (reply.isPresent()) {
        return afterFirstReply(reply.get(), replies, attempt);
      }
    }
    return PrintOutcome.NOT_RECEIVED;
  }

  /**
   * The outcome once the printer has answered. A "discarded" answer to a resend means the printer
   * did get an earlier attempt whose receipt was lost, so that attempt's end is awaited instead.
   */
  private PrintOutcome afterFirstReply(PrinterMessage first, Replies replies, int attempt) {
    // A printer that confirmed receipt may still be printing a long ticket after one
    // acknowledgement timeout (KAN-286): give it four before recording RECEIVED_NOT_PRINTED,
    // so a slow print is not misrecorded as a failed one.
    Instant deadline = clock.instant().plus(settings.ackTimeout().multipliedBy(4));
    PrinterMessage reply = first;
    while (reply.type() == PrinterMessage.Type.RECEIVED
        || (reply.type() == PrinterMessage.Type.DISCARDED && attempt > 1)) {
      Duration left = Duration.between(clock.instant(), deadline);
      Optional<PrinterMessage> next = left.isPositive() ? replies.next(left) : Optional.empty();
      if (next.isEmpty()) {
        return PrintOutcome.RECEIVED_NOT_PRINTED;
      }
      reply = next.get();
    }
    return switch (reply.type()) {
      case PRINTED -> PrintOutcome.PRINTED;
      case TIMED_OUT -> PrintOutcome.TIMED_OUT;
      default -> PrintOutcome.DISCARDED;
    };
  }
}

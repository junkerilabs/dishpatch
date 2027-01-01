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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 *
 * <p>A printer that works answers at once. One that lost its power answers nothing, and the tickets
 * for it would hold every background thread until it counts as offline. So one ticket at a time
 * waits that long for a printer; the others are sent too, but left for later when no answer comes
 * quickly (KAN-507).
 */
@Service
@ConditionalOnBooleanProperty("dishpatch.printing.enabled")
public class PrintJobs {

  private static final Logger log = LoggerFactory.getLogger(PrintJobs.class);

  /** How long a ticket waits for an answer while another one waits longer for the same printer. */
  static final Duration QUICK_ANSWER = Duration.ofSeconds(2);

  private final MqttPrinterConnection connection;
  private final PrintingSettings settings;
  private final MeterRegistry meters;
  private final Clock clock;

  /** Lets one ticket wait long at each printer, by command topic. */
  private final Map<String, Semaphore> longWaits = new ConcurrentHashMap<>();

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
   * The same for a restaurant's own broker (KAN-210).
   *
   * @param own the connection to it
   * @param ownSettings its settings
   * @return sends jobs through that broker
   */
  PrintJobs through(MqttPrinterConnection own, PrintingSettings ownSettings) {
    return new PrintJobs(own, ownSettings, meters, clock);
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
   * @throws PrinterUnansweredException when the printer does not answer while an earlier ticket
   *     waits for it too; call again later with the same ticket id
   */
  public PrintOutcome print(String commandTopic, String ticketId, byte[] escPos) {
    byte[] frame = PrintFrame.job(ticketId, settings.replyTopic(), escPos);
    PrintOutcome outcome;
    try (Replies replies = connection.expect(ticketId)) {
      outcome = send(commandTopic, frame, replies);
    }
    meters
        .counter("dishpatch.printing.jobs", "outcome", outcome.name().toLowerCase(Locale.ROOT))
        .increment();
    log.info("Print job {} to {} ended: {}", ticketId, commandTopic, outcome);
    return outcome;
  }

  /** How many acknowledgement timeouts a printer that confirmed receipt has to finish printing. */
  static final int PRINTING_TIMEOUTS = 4;

  /** Publishes until the printer confirms receipt, then waits for the job's end. */
  private PrintOutcome send(String commandTopic, byte[] frame, Replies replies) {
    Semaphore longWait = longWaits.computeIfAbsent(commandTopic, topic -> new Semaphore(1));
    boolean waitsLong = longWait.tryAcquire();
    int attempts = waitsLong ? settings.maxAttempts() : 1;
    Duration patience = waitsLong ? settings.ackTimeout() : QUICK_ANSWER;
    Optional<PrinterMessage> reply = Optional.empty();
    int attempt = 0;
    try {
      while (reply.isEmpty() && attempt < attempts) {
        attempt++;
        if (connection.publish(commandTopic, frame)) {
          reply = replies.next(patience);
        }
      }
    } finally {
      if (waitsLong) {
        longWait.release();
      }
    }
    if (reply.isPresent()) {
      return afterFirstReply(reply.get(), replies, attempt);
    }
    if (waitsLong || Thread.currentThread().isInterrupted()) {
      return PrintOutcome.NOT_RECEIVED;
    }
    throw new PrinterUnansweredException(commandTopic);
  }

  /**
   * The outcome once the printer has answered. A "discarded" answer to a resend means the printer
   * did get an earlier attempt whose receipt was lost, so that attempt's end is awaited instead.
   */
  private PrintOutcome afterFirstReply(PrinterMessage first, Replies replies, int attempt) {
    // A printer that confirmed receipt may still be printing a long ticket after one
    // acknowledgement timeout (KAN-286), so it gets this many before the job counts as received
    // but not printed.
    Instant deadline = clock.instant().plus(settings.ackTimeout().multipliedBy(PRINTING_TIMEOUTS));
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

package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Processes one stored Stripe event in the worker (KAN-115). An event already finished is left
 * alone, so a task that runs twice changes nothing. Payment events go through {@link
 * PaymentSettlement}, which re-reads the stored payment and order and verifies a success before the
 * order counts as paid, so late, repeated or out-of-order events are harmless. A new dispute flags
 * the payment for staff. Refund events go through {@link RefundSettlement} (KAN-118).
 *
 * <p>An event naming a payment or refund this application has not stored yet is not ignored
 * (KAN-255): the payment may have been made before its record committed, so the event stays
 * received and is retried with backoff. Only after the last retry is it dead-lettered as failed,
 * logged at error and counted, for staff to reconcile. Settlement is idempotent, so a retry after
 * the record appears settles exactly once. Event types with no handler are still ignored.
 */
@Service
public class StripeEventProcessor {

  /** The meter counting dead-lettered events for unknown payments, for alerting. */
  static final String DEAD_LETTER_METER = "dishpatch.stripe.events.unknown";

  /** Waits before each retry of an unknown-payment event; the last wait ends in dead-letter. */
  static final List<Duration> RETRY_DELAYS =
      List.of(
          Duration.ofMinutes(1),
          Duration.ofMinutes(5),
          Duration.ofMinutes(15),
          Duration.ofHours(1),
          Duration.ofHours(4),
          Duration.ofHours(12));

  private static final Logger LOG = LoggerFactory.getLogger(StripeEventProcessor.class);

  private final IntegrationEventRepository events;
  private final StripeEvents stripeEvents;
  private final PaymentSettlement settlement;
  private final RefundSettlement refunds;
  private final SchedulerClient scheduler;
  private final MeterRegistry meters;
  private final Clock clock;

  /**
   * Creates the processor.
   *
   * @param events reads and updates stored events
   * @param stripeEvents reads what a stored event reports
   * @param settlement applies payment reports and disputes
   * @param refunds applies refund reports
   * @param scheduler schedules retries of unknown-payment events
   * @param meters counts dead-lettered unknown-payment events
   * @param clock when an event finished or a retry is due
   */
  public StripeEventProcessor(
      IntegrationEventRepository events,
      StripeEvents stripeEvents,
      PaymentSettlement settlement,
      RefundSettlement refunds,
      SchedulerClient scheduler,
      MeterRegistry meters,
      Clock clock) {
    this.events = events;
    this.stripeEvents = stripeEvents;
    this.settlement = settlement;
    this.refunds = refunds;
    this.scheduler = scheduler;
    this.meters = meters;
    this.clock = clock;
  }

  /**
   * Processes a stored event of the current tenant.
   *
   * @param eventId the stored event
   */
  @Transactional
  public void process(UUID eventId) {
    events
        .findById(eventId)
        .filter(event -> event.getStatus() == IntegrationEvent.Status.RECEIVED)
        .ifPresent(this::handle);
  }

  private void handle(IntegrationEvent event) {
    StripeEvents.Data data;
    try {
      data = stripeEvents.read(event.getEventType(), event.getPayload());
    } catch (IllegalArgumentException unreadable) {
      LOG.error("Stripe event {} cannot be read", event.getId(), unreadable);
      event.markFailed("The event's payload cannot be read", clock.instant());
      return;
    }
    Outcome outcome =
        switch (data) {
          case StripeEvents.Data.PaymentUpdate update ->
              settlement.settle(update.payment()) == Settlement.UNKNOWN
                  ? Outcome.UNKNOWN
                  : Outcome.HANDLED;
          case StripeEvents.Data.DisputeOpened dispute ->
              settlement.dispute(dispute.paymentIntentId(), dispute.reason()) == Settlement.UNKNOWN
                  ? Outcome.UNKNOWN
                  : Outcome.HANDLED;
          case StripeEvents.Data.RefundUpdate update ->
              refunds.settle(update.refund()) == RefundSettlement.Outcome.UNKNOWN
                  ? Outcome.UNKNOWN
                  : Outcome.HANDLED;
          case StripeEvents.Data.Other other -> Outcome.OTHER;
        };
    switch (outcome) {
      case HANDLED -> event.markProcessed(clock.instant());
      case OTHER -> {
        LOG.info(
            "Stripe event {} of type {} needs nothing; ignored",
            event.getId(),
            event.getEventType());
        event.markIgnored(clock.instant());
      }
      case UNKNOWN -> retryOrDeadLetter(event);
      default -> throw new IllegalStateException("Unhandled outcome " + outcome);
    }
  }

  /**
   * Keeps an unknown-payment event received and schedules its next try, or dead-letters it once the
   * retries run out. The retry task instance carries the attempt number, so scheduling the same
   * retry twice is a no-op, and it is scheduled in this transaction (ADR 0013).
   */
  private void retryOrDeadLetter(IntegrationEvent event) {
    int attempt = event.getAttempts();
    if (attempt >= RETRY_DELAYS.size()) {
      LOG.atError()
          .setMessage("Stripe event names a payment or refund that was never stored; giving up")
          .addKeyValue("eventId", event.getId())
          .addKeyValue("eventType", event.getEventType())
          .addKeyValue("attempts", attempt)
          .log();
      meters.counter(DEAD_LETTER_METER, "outcome", "dead_letter").increment();
      event.markFailed(
          "No payment or refund is stored for this event after %d retries".formatted(attempt),
          clock.instant());
      return;
    }
    event.recordFailedAttempt("No payment or refund is stored for this event yet");
    LOG.info(
        "Stripe event {} of type {} names nothing stored yet; retry {} in {}",
        event.getId(),
        event.getEventType(),
        attempt + 1,
        RETRY_DELAYS.get(attempt));
    scheduler.scheduleIfNotExists(
        StripeEventTask.TASK
            .instance("%s-retry-%d".formatted(event.getId(), attempt + 1))
            .data(StripeEventTask.of(event.getId()))
            .scheduledTo(clock.instant().plus(RETRY_DELAYS.get(attempt))));
  }

  /** What handling an event found. */
  private enum Outcome {
    HANDLED,
    OTHER,
    UNKNOWN
  }
}

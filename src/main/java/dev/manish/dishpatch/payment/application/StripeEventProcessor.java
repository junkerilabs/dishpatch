package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Processes one stored Stripe event in the worker (KAN-115). An event already finished is left
 * alone, so a task that runs twice changes nothing. Payment events go through {@link
 * PaymentSettlement}, which re-reads the stored payment and order and verifies a success before the
 * order counts as paid, so late, repeated or out-of-order events are harmless. Refund events go
 * through {@link RefundSettlement} (KAN-118), dispute events through {@link Disputes} (KAN-223),
 * and connected account events through {@link PaymentAccountSync} (KAN-219). Other types are
 * marked ignored.
 *
 * <p>An event naming a payment or refund this application has not stored yet is not ignored when it
 * is this restaurant's own (KAN-255): a payment event carrying the id of an order of this tenant,
 * or a refund event carrying a refund id. The record may not have committed when the webhook
 * arrived, so processing throws and the task's retry policy runs it again with backoff; settlement
 * is idempotent, so a retry after the record appears settles exactly once. An unknown event with no
 * such id, or naming another restaurant's order, can never match anything here and is ignored at
 * once instead of being retried.
 */
@Service
public class StripeEventProcessor {

  private static final Logger LOG = LoggerFactory.getLogger(StripeEventProcessor.class);

  private final IntegrationEventRepository events;
  private final StripeEvents stripeEvents;
  private final PaymentSettlement settlement;
  private final RefundSettlement refunds;
  private final Disputes disputes;
  private final PaymentAccountSync accounts;
  private final PayableOrders orders;
  private final Clock clock;

  /**
   * Creates the processor.
   *
   * @param events reads and updates stored events
   * @param stripeEvents reads what a stored event reports
   * @param settlement applies payment reports
   * @param refunds applies refund reports
   * @param disputes applies dispute reports
   * @param accounts applies connected account reports
   * @param orders tells whether a payment event's order belongs to this tenant
   * @param clock when an event finished
   */
  public StripeEventProcessor(
      IntegrationEventRepository events,
      StripeEvents stripeEvents,
      PaymentSettlement settlement,
      RefundSettlement refunds,
      Disputes disputes,
      PaymentAccountSync accounts,
      PayableOrders orders,
      Clock clock) {
    this.events = events;
    this.stripeEvents = stripeEvents;
    this.settlement = settlement;
    this.refunds = refunds;
    this.disputes = disputes;
    this.accounts = accounts;
    this.orders = orders;
    this.clock = clock;
  }

  /**
   * Processes a stored event of the current tenant.
   *
   * @param eventId the stored event
   * @throws IllegalStateException when the event is this restaurant's own but names a payment or
   *     refund not stored yet, so the task retries it with backoff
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
                  ? unknownPayment(update)
                  : Outcome.HANDLED;
          case StripeEvents.Data.DisputeUpdate update ->
              disputes.report(update.dispute()) ? Outcome.HANDLED : Outcome.NEVER_MATCHES;
          case StripeEvents.Data.RefundUpdate update ->
              refunds.settle(update.refund()) == RefundSettlement.Outcome.UNKNOWN
                  ? update.refund().refundId().isPresent() ? Outcome.RETRY : Outcome.NEVER_MATCHES
                  : Outcome.HANDLED;
          case StripeEvents.Data.AccountUpdate update ->
              accounts.report(
                      event.getLocationId(), update.accountId(), update.status(), update.asOf())
                  ? Outcome.HANDLED
                  : Outcome.NEVER_MATCHES;
          case StripeEvents.Data.AccountDisconnected disconnected ->
              accounts.disconnect(
                      event.getLocationId(), disconnected.accountId(), disconnected.at())
                  ? Outcome.HANDLED
                  : Outcome.NEVER_MATCHES;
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
      case NEVER_MATCHES -> {
        LOG.info(
            "Stripe event {} of type {} names nothing of this restaurant; ignored",
            event.getId(),
            event.getEventType());
        event.markIgnored(clock.instant());
      }
      case RETRY ->
          throw new IllegalStateException(
              "Stripe event %s of type %s names a payment or refund of this restaurant that is"
                      .formatted(event.getId(), event.getEventType())
                  + " not stored yet; the task will retry it");
      default -> throw new IllegalStateException("Unhandled outcome " + outcome);
    }
  }

  /**
   * Whether an unknown payment event is this restaurant's own: it carries the id of an order this
   * tenant has, so only its payment record is missing and a retry can settle it. No order id, an
   * unreadable one, or another restaurant's order can never match here.
   */
  private Outcome unknownPayment(StripeEvents.Data.PaymentUpdate update) {
    Optional<UUID> orderId =
        Optional.ofNullable(update.payment().metadata().get(PaymentVerification.ORDER_ID))
            .flatMap(StripeEventProcessor::uuid);
    return orderId.filter(id -> orders.find(id).isPresent()).isPresent()
        ? Outcome.RETRY
        : Outcome.NEVER_MATCHES;
  }

  private static Optional<UUID> uuid(String text) {
    try {
      return Optional.of(UUID.fromString(text));
    } catch (IllegalArgumentException notOurs) {
      return Optional.empty();
    }
  }

  /** What handling an event found. */
  private enum Outcome {
    HANDLED,
    OTHER,
    NEVER_MATCHES,
    RETRY
  }
}

package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import io.micrometer.core.instrument.MeterRegistry;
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
 * and connected account events through {@link PaymentAccountSync} (KAN-219). Other types are marked
 * ignored.
 *
 * <p>An event naming a payment or refund this application has not stored yet is not ignored when it
 * is this restaurant's own (KAN-255): a payment or refund event carrying the id of an order of this
 * tenant (a refund event also its refund id). The record may not have committed when the webhook
 * arrived, so processing throws {@link UnknownStripeObjectException} and the task's retry policy
 * runs it again with backoff; settlement is idempotent, so a retry after the record appears settles
 * exactly once. An unknown event with no such id, or naming another restaurant's order, can never
 * match anything here and is ignored at once instead of being retried. Each outcome counts in
 * {@value #UNKNOWN_EVENTS}, and so does a retried event that the task gives up on, which is the
 * alert to watch.
 *
 * <p>An event of a handled type whose payload cannot be read is set aside as failed at once, since
 * no retry can fix it. It counts as {@code unreadable} in the same meter and raises the same alert
 * (KAN-278).
 */
@Service
public class StripeEventProcessor {

  /** Counts events that could not be applied as they arrived, tagged by what happened. */
  public static final String UNKNOWN_EVENTS = "dishpatch.stripe.events.unknown";

  private static final Logger LOG = LoggerFactory.getLogger(StripeEventProcessor.class);

  private final IntegrationEventRepository events;
  private final StripeEvents stripeEvents;
  private final PaymentSettlement settlement;
  private final RefundSettlement refunds;
  private final Disputes disputes;
  private final GiftCardPurchases giftCards;
  private final PaymentCharges charges;
  private final PaymentAccountSync accounts;
  private final PayableOrders orders;
  private final MeterRegistry meters;
  private final Clock clock;

  /**
   * Creates the processor.
   *
   * @param events reads and updates stored events
   * @param stripeEvents reads what a stored event reports
   * @param settlement applies payment reports
   * @param refunds applies refund reports
   * @param disputes applies dispute reports
   * @param giftCards applies reports about gift cards that guests buy on the website
   * @param charges applies charge and application fee reports
   * @param accounts applies connected account reports
   * @param orders tells whether an event's order belongs to this tenant
   * @param meters counts unknown events
   * @param clock when an event finished
   */
  public StripeEventProcessor(
      IntegrationEventRepository events,
      StripeEvents stripeEvents,
      PaymentSettlement settlement,
      RefundSettlement refunds,
      Disputes disputes,
      GiftCardPurchases giftCards,
      PaymentCharges charges,
      PaymentAccountSync accounts,
      PayableOrders orders,
      MeterRegistry meters,
      Clock clock) {
    this.events = events;
    this.stripeEvents = stripeEvents;
    this.settlement = settlement;
    this.refunds = refunds;
    this.disputes = disputes;
    this.giftCards = giftCards;
    this.charges = charges;
    this.accounts = accounts;
    this.orders = orders;
    this.meters = meters;
    this.clock = clock;
  }

  /**
   * Processes a stored event of the current tenant.
   *
   * @param eventId the stored event
   * @throws UnknownStripeObjectException when the event is this restaurant's own but names a
   *     payment or refund not stored yet, so the task retries it with backoff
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
      count("unreadable");
      event.markFailed("The event's payload cannot be read", clock.instant());
      return;
    }
    Outcome outcome =
        switch (data) {
          case StripeEvents.Data.PaymentUpdate update when giftCards.settle(update.payment()) ->
              Outcome.HANDLED;
          case StripeEvents.Data.PaymentUpdate update ->
              settlement.settle(update.payment()) == Settlement.UNKNOWN
                  ? ownOrder(
                      Optional.ofNullable(
                              update.payment().metadata().get(PaymentVerification.ORDER_ID))
                          .flatMap(StripeEventProcessor::uuid))
                  : Outcome.HANDLED;
          case StripeEvents.Data.DisputeUpdate update ->
              giftCards.disputed(update.dispute()) || disputes.report(update.dispute())
                  ? Outcome.HANDLED
                  : Outcome.NEVER_MATCHES;
          // A charge or fee report for a payment not stored yet needs nothing: PaymentCharges logs
          // it, and the charge's later events carry the same values.
          case StripeEvents.Data.ChargeUpdate charge ->
              charges.report(charge) ? Outcome.HANDLED : Outcome.OTHER;
          case StripeEvents.Data.ApplicationFeeCreated fee ->
              charges.applicationFee(fee.chargeId(), fee.applicationFeeId())
                  ? Outcome.HANDLED
                  : Outcome.OTHER;
          case StripeEvents.Data.RefundUpdate update ->
              switch (refunds.settle(update.refund())) {
                case UNKNOWN ->
                    update.refund().refundId().isPresent()
                        ? ownOrder(update.orderId())
                        : Outcome.NEVER_MATCHES;
                case MISMATCHED -> Outcome.NEVER_MATCHES;
                case UNCHANGED, SUCCEEDED, FAILED -> Outcome.HANDLED;
              };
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
        count("ignored");
        LOG.info(
            "Stripe event {} of type {} names nothing of this restaurant; ignored",
            event.getId(),
            event.getEventType());
        event.markIgnored(clock.instant());
      }
      case RETRY -> {
        count("retry");
        throw new UnknownStripeObjectException(event.getId(), event.getEventType());
      }
      // Checkstyle asks a switch statement for a default; every outcome is handled above.
      default -> throw new IllegalStateException("Unhandled outcome %s".formatted(outcome));
    }
  }

  /**
   * Counts a retried event that its task gave up on: the alert to watch (KAN-255). The event stays
   * received and its task is kept, so it can be run again by hand (docs/operations/jobs.md).
   */
  void gaveUp() {
    count("dead_letter");
  }

  private void count(String outcome) {
    meters.counter(UNKNOWN_EVENTS, "outcome", outcome).increment();
  }

  /**
   * Whether an unknown payment or refund event is this restaurant's own: it carries the id of an
   * order this tenant has, so only the payment or refund record is missing and a retry can settle
   * it. No order id, an unreadable one, or another restaurant's order can never match here.
   */
  private Outcome ownOrder(Optional<UUID> orderId) {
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

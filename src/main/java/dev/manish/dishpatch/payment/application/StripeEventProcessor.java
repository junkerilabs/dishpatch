package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Processes one stored Stripe event in the worker (KAN-115). An event already finished is left
 * alone, so a task that runs twice changes nothing. Payment events go through {@link
 * PaymentSettlement}, which re-reads the stored payment and order and verifies a success before the
 * order counts as paid, so late, repeated or out-of-order events are harmless. Other types, and
 * payments this application did not create, are marked ignored. Refund events go through {@link
 * RefundSettlement} (KAN-118), dispute events through {@link Disputes} (KAN-223), and connected
 * account events through {@link PaymentAccountSync} (KAN-219).
 */
@Service
public class StripeEventProcessor {

  private static final Logger LOG = LoggerFactory.getLogger(StripeEventProcessor.class);

  private final IntegrationEventRepository events;
  private final StripeEvents stripeEvents;
  private final PaymentSettlement settlement;
  private final RefundSettlement refunds;
  private final Disputes disputes;
  private final PaymentCharges charges;
  private final PaymentAccountSync accounts;
  private final Clock clock;

  /**
   * Creates the processor.
   *
   * @param events reads and updates stored events
   * @param stripeEvents reads what a stored event reports
   * @param settlement applies payment reports
   * @param refunds applies refund reports
   * @param disputes applies dispute reports
   * @param charges applies charge and application fee reports
   * @param accounts applies connected account reports
   * @param clock when an event finished
   */
  public StripeEventProcessor(
      IntegrationEventRepository events,
      StripeEvents stripeEvents,
      PaymentSettlement settlement,
      RefundSettlement refunds,
      Disputes disputes,
      PaymentCharges charges,
      PaymentAccountSync accounts,
      Clock clock) {
    this.events = events;
    this.stripeEvents = stripeEvents;
    this.settlement = settlement;
    this.refunds = refunds;
    this.disputes = disputes;
    this.charges = charges;
    this.accounts = accounts;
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
    boolean known =
        switch (data) {
          case StripeEvents.Data.PaymentUpdate update ->
              settlement.settle(update.payment()) != Settlement.UNKNOWN;
          case StripeEvents.Data.DisputeUpdate update -> disputes.report(update.dispute());
          case StripeEvents.Data.ChargeUpdate charge -> charges.report(charge);
          case StripeEvents.Data.ApplicationFeeCreated fee ->
              charges.applicationFee(fee.chargeId(), fee.applicationFeeId());
          case StripeEvents.Data.RefundUpdate update ->
              refunds.settle(update.refund()) != RefundSettlement.Outcome.UNKNOWN;
          case StripeEvents.Data.AccountUpdate update ->
              accounts.report(
                  event.getLocationId(), update.accountId(), update.status(), update.asOf());
          case StripeEvents.Data.AccountDisconnected disconnected ->
              accounts.disconnect(
                  event.getLocationId(), disconnected.accountId(), disconnected.at());
          case StripeEvents.Data.Other other -> false;
        };
    if (!known) {
      LOG.info(
          "Stripe event {} of type {} needs nothing; ignored", event.getId(), event.getEventType());
      event.markIgnored(clock.instant());
    } else {
      event.markProcessed(clock.instant());
    }
  }
}

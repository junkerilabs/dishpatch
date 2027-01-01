package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StripeEventProcessorTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final UUID ORDER_ID = UUID.randomUUID();
  private static final ReportedPayment SUCCEEDED =
      new ReportedPayment(
          "pi_1", PaymentStatus.SUCCEEDED, 250, Currency.getInstance("USD"), Map.of());
  private static final ReportedPayment OURS =
      new ReportedPayment(
          "pi_2",
          PaymentStatus.SUCCEEDED,
          250,
          Currency.getInstance("USD"),
          Map.of(PaymentVerification.ORDER_ID, ORDER_ID.toString()));

  private final IntegrationEventRepository events = mock(IntegrationEventRepository.class);
  private final StripeEvents stripeEvents = mock(StripeEvents.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final RefundSettlement refunds = mock(RefundSettlement.class);
  private final PaymentAccountSync accounts = mock(PaymentAccountSync.class);
  private final Disputes disputes = mock(Disputes.class);
  private final GiftCardPurchases giftCards = mock(GiftCardPurchases.class);
  private final PaymentCharges charges = mock(PaymentCharges.class);
  private final PayableOrders orders = mock(PayableOrders.class);
  private final StripeEventProcessor processor =
      new StripeEventProcessor(
          events,
          stripeEvents,
          settlement,
          refunds,
          disputes,
          giftCards,
          charges,
          accounts,
          orders,
          meters,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final UUID id = UUID.randomUUID();
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void paymentEvents_goThroughSettlement_once() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED)).thenReturn(Settlement.PAID);

    processor.process(id);
    processor.process(id);

    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    assertThat(event.getProcessedAt()).contains(NOW);
    verify(settlement, times(1)).settle(SUCCEEDED);
  }

  @Test
  void disputeEvents_goThroughDisputes() {
    final IntegrationEvent event = stored("charge.dispute.closed");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.DisputeUpdate(dispute("pi_1")));
    when(disputes.report(dispute("pi_1"))).thenReturn(true);

    processor.process(id);

    verify(disputes).report(dispute("pi_1"));
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
  }

  @Test
  void giftCardsPaymentsAndDisputes_neverReachTheOrders() {
    final IntegrationEvent paid = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(
            new StripeEvents.Data.PaymentUpdate(SUCCEEDED),
            new StripeEvents.Data.DisputeUpdate(dispute("pi_1")));
    when(giftCards.settle(SUCCEEDED)).thenReturn(true);
    when(giftCards.disputed(dispute("pi_1"))).thenReturn(true);

    processor.process(id);
    final IntegrationEvent disputed = stored("charge.dispute.created");
    processor.process(id);

    assertThat(paid.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    assertThat(disputed.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    verifyNoInteractions(settlement, disputes);
  }

  @Test
  void refundEvents_goThroughRefundSettlement() {
    ReportedRefund report =
        new ReportedRefund(Optional.empty(), "re_1", RefundStatus.SUCCEEDED, Optional.empty());
    final IntegrationEvent known = stored("refund.updated");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.RefundUpdate(report));
    when(refunds.settle(report)).thenReturn(RefundSettlement.Outcome.SUCCEEDED);
    processor.process(id);

    final IntegrationEvent unknown = stored("refund.updated");
    when(refunds.settle(report)).thenReturn(RefundSettlement.Outcome.UNKNOWN);
    processor.process(id);

    assertThat(known.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    // No refund id of ours, so it can never match here and is ignored, not retried (KAN-255).
    assertThat(unknown.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);

    ReportedRefund ours =
        new ReportedRefund(
            Optional.of(UUID.randomUUID()), "re_2", RefundStatus.SUCCEEDED, Optional.empty());
    final IntegrationEvent retry = stored("refund.updated");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.RefundUpdate(ours, Optional.of(ORDER_ID)));
    when(refunds.settle(ours)).thenReturn(RefundSettlement.Outcome.UNKNOWN);
    when(orders.find(ORDER_ID)).thenReturn(Optional.of(mock(PayableOrder.class)));
    assertThatThrownBy(() -> processor.process(id))
        .isInstanceOf(UnknownStripeObjectException.class)
        .hasMessageContaining("not stored yet");
    assertThat(retry.getStatus()).isEqualTo(IntegrationEvent.Status.RECEIVED);
    assertThat(unknownEvents("retry")).isEqualTo(1);
  }

  @Test
  void unknownRefundOfAnotherRestaurant_isIgnoredNotRetried() {
    // A refund id of this application, but the order belongs to another restaurant: this tenant
    // can never store that refund, so retrying would only storm (KAN-255).
    ReportedRefund theirs =
        new ReportedRefund(
            Optional.of(UUID.randomUUID()), "re_3", RefundStatus.SUCCEEDED, Optional.empty());
    final IntegrationEvent foreign = stored("refund.updated");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.RefundUpdate(theirs, Optional.of(ORDER_ID)));
    when(refunds.settle(theirs)).thenReturn(RefundSettlement.Outcome.UNKNOWN);
    when(orders.find(ORDER_ID)).thenReturn(Optional.empty());
    processor.process(id);

    // No order id in the metadata at all: same.
    final IntegrationEvent anonymous = stored("refund.updated");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.RefundUpdate(theirs));
    processor.process(id);

    assertThat(foreign.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
    assertThat(anonymous.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
    assertThat(unknownEvents("ignored")).isEqualTo(2);
    assertThat(unknownEvents("retry")).isZero();
  }

  @Test
  void gaveUp_countsTheDeadLetter() {
    processor.gaveUp();

    assertThat(unknownEvents("dead_letter")).isEqualTo(1);
  }

  private double unknownEvents(String outcome) {
    var counter =
        meters.find(StripeEventProcessor.UNKNOWN_EVENTS).tag("outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void disputesOfUnknownPayments_areIgnored() {
    final IntegrationEvent event = stored("charge.dispute.created");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.DisputeUpdate(dispute("pi_9")));
    when(disputes.report(dispute("pi_9"))).thenReturn(false);

    processor.process(id);

    // A dispute carries no order or refund id of ours; an unknown payment is not this
    // restaurant's, so it is ignored instead of retried (KAN-255).
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
  }

  private static ReportedDispute dispute(String intentId) {
    return new ReportedDispute(
        "dp_1",
        intentId,
        "ch_1",
        250,
        Currency.getInstance("USD"),
        "fraudulent",
        DisputeStatus.LOST,
        Optional.empty());
  }

  @Test
  void unknownPayment_settlesOnceItsRecordAppears_withoutDoubleSettlement() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.PaymentUpdate(OURS));
    when(settlement.settle(OURS))
        .thenReturn(Settlement.UNKNOWN, Settlement.PAID, Settlement.UNCHANGED);
    when(orders.find(ORDER_ID)).thenReturn(Optional.of(mock(PayableOrder.class)));

    // Ours but not stored yet: throw, so the task retries it with backoff (KAN-255).
    assertThatThrownBy(() -> processor.process(id))
        .isInstanceOf(UnknownStripeObjectException.class);
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.RECEIVED);

    // The retry after the payment record commits settles it; a further run changes nothing.
    processor.process(id);
    processor.process(id);
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    verify(settlement, times(2)).settle(OURS);
  }

  @Test
  void unknownPaymentThatCanNeverMatch_isIgnoredNotRetried() {
    // No order id at all: not created by this application.
    final IntegrationEvent anonymous = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED)).thenReturn(Settlement.UNKNOWN);
    processor.process(id);
    assertThat(anonymous.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);

    // Another restaurant's order id: this tenant has no such order.
    final IntegrationEvent misrouted = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.PaymentUpdate(OURS));
    when(settlement.settle(OURS)).thenReturn(Settlement.UNKNOWN);
    when(orders.find(ORDER_ID)).thenReturn(Optional.empty());
    processor.process(id);
    assertThat(misrouted.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
  }

  @Test
  void otherTypes_areIgnored_andUnknownAnonymousPayments_areIgnoredToo() {
    final IntegrationEvent other = stored("charge.updated");
    when(stripeEvents.read(any(), any())).thenReturn(new StripeEvents.Data.Other());
    processor.process(id);

    final IntegrationEvent unknown = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.PaymentUpdate(SUCCEEDED));
    when(settlement.settle(SUCCEEDED)).thenReturn(Settlement.UNKNOWN);
    processor.process(id);

    assertThat(other.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
    assertThat(unknown.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
  }

  @Test
  void unreadablePayloads_fail() {
    final IntegrationEvent event = stored("payment_intent.succeeded");
    when(stripeEvents.read(any(), any())).thenThrow(new IllegalArgumentException("bad"));

    processor.process(id);

    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.FAILED);
    assertThat(event.getError()).contains("The event's payload cannot be read");
    // Nobody retries it, so the alert has to count it (KAN-278).
    assertThat(unknownEvents("unreadable")).isEqualTo(1);
  }

  @Test
  void process_doesNothingForEventsThatAreGone() {
    when(events.findById(id)).thenReturn(Optional.empty());

    processor.process(id);

    verify(events).findById(id);
    verifyNoMoreInteractions(events);
  }

  @Test
  void accountEvents_goThroughTheSync_andAreIgnoredForAnotherAccount() {
    final IntegrationEvent update = stored("account.updated");
    AccountStatus status = new AccountStatus(false, true, true, List.of("external_account"));
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.AccountUpdate("acct_1", status, NOW));
    when(accounts.report(update.getLocationId(), "acct_1", status, NOW)).thenReturn(true);

    processor.process(id);

    assertThat(update.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);

    final IntegrationEvent disconnect = stored("account.application.deauthorized");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.AccountDisconnected("acct_other", NOW));

    processor.process(id);

    verify(accounts).disconnect(disconnect.getLocationId(), "acct_other", NOW);
    assertThat(disconnect.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
  }

  private IntegrationEvent stored(String type) {
    IntegrationEvent event =
        IntegrationEvent.received(
            UUID.randomUUID(), IntegrationProvider.STRIPE, "evt_1", type, Map.of());
    when(events.findById(id)).thenReturn(Optional.of(event));
    return event;
  }

  @Test
  void chargeAndApplicationFeeEvents_goThroughPaymentCharges() {
    StripeEvents.Data.ChargeUpdate charge =
        new StripeEvents.Data.ChargeUpdate(
            "pi_1", "ch_1", Optional.of("fee_1"), Optional.of("txn_1"));
    final IntegrationEvent known = stored("charge.updated");
    when(stripeEvents.read(any(), any())).thenReturn(charge);
    when(charges.report(charge)).thenReturn(true);
    processor.process(id);

    final IntegrationEvent early = stored("application_fee.created");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.ApplicationFeeCreated("ch_9", "fee_9"));
    when(charges.applicationFee("ch_9", "fee_9")).thenReturn(false);
    processor.process(id);

    assertThat(known.getStatus()).isEqualTo(IntegrationEvent.Status.PROCESSED);
    assertThat(early.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
    verify(charges).report(charge);
  }
}

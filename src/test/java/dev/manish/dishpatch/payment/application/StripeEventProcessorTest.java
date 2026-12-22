package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StripeEventProcessorTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final ReportedPayment SUCCEEDED =
      new ReportedPayment(
          "pi_1", PaymentStatus.SUCCEEDED, 250, Currency.getInstance("USD"), Map.of());

  private final IntegrationEventRepository events = mock(IntegrationEventRepository.class);
  private final StripeEvents stripeEvents = mock(StripeEvents.class);
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final RefundSettlement refunds = mock(RefundSettlement.class);
  private final PaymentAccountSync accounts = mock(PaymentAccountSync.class);
  private final Disputes disputes = mock(Disputes.class);
  private final PaymentCharges charges = mock(PaymentCharges.class);
  private final StripeEventProcessor processor =
      new StripeEventProcessor(
          events,
          stripeEvents,
          settlement,
          refunds,
          disputes,
          charges,
          accounts,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final UUID id = UUID.randomUUID();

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
    assertThat(unknown.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
  }

  @Test
  void disputesOfUnknownPayments_areIgnored() {
    final IntegrationEvent event = stored("charge.dispute.created");
    when(stripeEvents.read(any(), any()))
        .thenReturn(new StripeEvents.Data.DisputeUpdate(dispute("pi_9")));
    when(disputes.report(dispute("pi_9"))).thenReturn(false);

    processor.process(id);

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
  void otherTypes_andUnknownPayments_areIgnored() {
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

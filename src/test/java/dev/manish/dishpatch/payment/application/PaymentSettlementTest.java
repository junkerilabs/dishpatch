package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentAccountStopped;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class PaymentSettlementTest {

  private static final Money TOTAL = Money.of("2.50", "USD");

  private final UUID tenantId = UUID.randomUUID();
  private final UUID orderId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final PayableOrders orders = mock(PayableOrders.class);
  private final RefundRequests refunds = mock(RefundRequests.class);
  private final TillLedger ledgers = mock(TillLedger.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private static final Instant NOW = Instant.parse("2026-12-21T10:30:00Z");

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final PaymentSettlement settlement =
      new PaymentSettlement(
          payments, orders, refunds, ledgers, events, meters, Clock.fixed(NOW, ZoneOffset.UTC));
  private Payment payment;
  private TenantContext.Scope tenant;

  @BeforeEach
  void storePayment() {
    tenant = TenantContext.open(tenantId);
    payment =
        Payment.stripe(
            orderId, locationId, 1, "pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD, TOTAL);
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
    when(payments.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    order(true);
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void matchingSuccess_marksTheOrderPaidAndAuditsIt() {
    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.PAID);

    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    verify(orders).markPaid(orderId);
    assertThat(audited().action()).isEqualTo("PAYMENT_RECEIVED");
  }

  @Test
  void successOfTheWrongAmount_goesBack_isFlagged_andLeavesTheOrderUnpaid() {
    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 249, orderId)))
        .isEqualTo(Settlement.REFUNDED);

    // What the card was charged goes back, not what the order came to.
    verify(refunds).sendBackUncounted(eq(payment), eq(Money.of("2.49", "USD")), anyString());
    assertThat(payment.isCounted()).isFalse();
    assertThat(payment.isLive()).isFalse();
    assertThat(payment.getFlagReason()).isPresent();
    assertThat(payment.getFlaggedAt()).contains(NOW);
    verify(orders, never()).markPaid(any());
    AuditEvent event = audited();
    assertThat(event.action()).isEqualTo("PAYMENT_FLAGGED");
    assertThat(event.outcome()).isEqualTo(AuditEvent.Outcome.FAILURE);
    assertThat(event.targetId()).isEqualTo(payment.getId().toString());
    // The alert counter moves once per new flag (KAN-257).
    assertThat(meters.counter(PaymentSettlement.FLAGGED_METER, "outcome", "flagged").count())
        .isEqualTo(1.0);
  }

  @Test
  void repeatedMismatch_isFlaggedAndGivenBackOnce() {
    settlement.settle(report(PaymentStatus.SUCCEEDED, 249, orderId));

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 249, orderId)))
        .isEqualTo(Settlement.UNCHANGED);

    verify(refunds, times(1)).sendBackUncounted(any(), any(), any());
    verify(events).publishEvent(any(AuditEvent.class));
  }

  @Test
  void repeatedSuccessForPaidOrders_changesNothingMore() {
    payment.update(PaymentStatus.SUCCEEDED);
    order(false);

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.UNCHANGED);

    verify(orders, never()).markPaid(any());
  }

  @Test
  void secondSuccessForPaidOrders_goesBack_andIsFlagged() {
    order(false);

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.REFUNDED);
    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.UNCHANGED);

    verify(refunds, times(1)).sendBackUncounted(payment, TOTAL, PaymentSettlement.PAID_TWICE);
    assertThat(payment.isCounted()).isFalse();
    assertThat(payment.getFlagReason()).contains(PaymentSettlement.PAID_TWICE);
    verify(orders, never()).markPaid(any());
    assertThat(audited().action()).isEqualTo("PAYMENT_FLAGGED");
  }

  @Test
  void secondSuccessOfAnotherAmount_forPaidOrders_goesBackToo() {
    order(false);

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 260, orderId)))
        .isEqualTo(Settlement.REFUNDED);

    verify(refunds)
        .sendBackUncounted(payment, Money.of("2.60", "USD"), PaymentSettlement.PAID_TWICE);
  }

  @Test
  void successForAttemptEndedHereAsCancelled_goesBack_onlyWhenAnotherPaymentPaidTheOrder() {
    payment.update(PaymentStatus.CANCELED);
    order(false);

    // Its own success, reported again.
    settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId));
    verify(refunds, never()).sendBackUncounted(any(), any(), any());

    when(payments.readFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.of(mock(Payment.class)));
    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.REFUNDED);
    verify(refunds).sendBackUncounted(payment, TOTAL, PaymentSettlement.PAID_TWICE);
  }

  @Test
  void paidOrderThatStaffChangedSince_keepsItsPayment_whenTheSuccessIsReportedAgain() {
    payment.update(PaymentStatus.SUCCEEDED);
    order(false);

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 200, orderId)))
        .isEqualTo(Settlement.FLAGGED);

    verify(refunds, never()).sendBackUncounted(any(), any(), any());
    assertThat(payment.isCounted()).isTrue();
  }

  @Test
  void disconnectedAccount_flagsWhatWasStillOpenOnIt() {
    when(payments.findByProviderAccountIdAndStatusNotInOrderByCreatedAtDescIdDesc(
            eq("acct_1"), any(), any()))
        .thenReturn(List.of(payment));

    settlement.onAccountStopped(
        new PaymentAccountStopped(locationId, "acct_1", Reason.CHARGES_DISABLED));
    assertThat(payment.hasOpenFlag()).isFalse();

    settlement.onAccountStopped(
        new PaymentAccountStopped(locationId, "acct_1", Reason.DISCONNECTED));
    assertThat(payment.getFlagReason()).contains(PaymentSettlement.ACCOUNT_DISCONNECTED);
  }

  @Test
  void successForAttemptEndedHereAsCancelled_paysTheOrder_andIsFlagged() {
    payment.update(PaymentStatus.CANCELED);

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.PAID);

    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(payment.getFlagReason()).contains(Payment.SUCCEEDED_AFTER_CANCEL);
    verify(orders).markPaid(orderId);
    verify(events, times(2)).publishEvent(any(AuditEvent.class));
  }

  @Test
  void successForCancelledOrders_recordsTheMoney_andGivesItBackInFull() {
    order(OrderStatus.CANCELLED, true);
    when(refunds.refundCancelled(orderId)).thenReturn(Optional.of(mock(RefundView.class)));

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.REFUNDED);

    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(payment.getFlagReason()).isEmpty();
    verify(orders).markPaid(orderId);
    verify(refunds).refundCancelled(orderId);
    AuditEvent event = audited();
    assertThat(event.action()).isEqualTo("PAYMENT_REFUNDED_AFTER_CANCEL");
    assertThat(event.outcome()).isEqualTo(AuditEvent.Outcome.SUCCESS);
  }

  @Test
  void successForOrdersTheSystemCancelled_isFlaggedForStaff_andTheOrderStaysCancelled() {
    order(OrderStatus.CANCELLED, true);
    when(refunds.refundCancelled(orderId)).thenReturn(Optional.empty());

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.FLAGGED);

    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(payment.getFlagReason()).contains(PaymentSettlement.CANCELLED_BEFORE_PAYMENT);
    assertThat(payment.getFlaggedAt()).contains(NOW);
    verify(orders).markPaid(orderId);
    assertThat(audited().action()).isEqualTo("PAYMENT_FLAGGED");
  }

  @Test
  void repeatedSuccessForCancelledOrders_changesNothingMore() {
    payment.update(PaymentStatus.SUCCEEDED);
    order(OrderStatus.CANCELLED, false);

    assertThat(settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId)))
        .isEqualTo(Settlement.UNCHANGED);

    assertThat(payment.getFlagReason()).isEmpty();
    verify(orders, never()).markPaid(any());
    verify(refunds, never()).refundCancelled(any());
    verify(events, never()).publishEvent(any(AuditEvent.class));
  }

  @Test
  void disputeOfAnAlreadyFlaggedPayment_isStillShownToStaff() {
    settlement.settle(report(PaymentStatus.SUCCEEDED, 249, orderId));

    assertThat(settlement.dispute("pi_1", "fraudulent")).isEqualTo(Settlement.FLAGGED);

    assertThat(payment.getFlagReason())
        .hasValueSatisfying(reason ->
            assertThat(reason)
                .startsWith("The customer disputed this payment with their bank")
                .contains("(reason: fraudulent)")
                .contains("does not match its order"));
    verify(payments, times(2)).saveAndFlush(payment);
  }

  /** Resolving the dispute must not hide that the refund never left (KAN-334). */
  @Test
  void failedRefund_ofDisputedPayment_leadsItsFlag_andTheRepeatedDisputeChangesNothing() {
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));
    settlement.dispute("pi_1", "fraudulent");

    settlement.refundFailed(payment.getId(), "Refund 1 did not go through");
    settlement.dispute("pi_1", "fraudulent");

    assertThat(payment.getFlagReason())
        .hasValueSatisfying(reason ->
            assertThat(reason)
                .startsWith("Refund 1 did not go through")
                .containsOnlyOnce("The customer disputed this payment"));
    verify(payments, times(2)).saveAndFlush(payment);
  }

  @Test
  void failedRefund_flagsThePaymentForStaff_onceForEachRefund() {
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));

    settlement.refundFailed(payment.getId(), "Refund 1 did not go through");
    settlement.refundFailed(payment.getId(), "Refund 1 did not go through");

    assertThat(payment.getFlagReason()).contains("Refund 1 did not go through");
    verify(payments, times(1)).saveAndFlush(payment);
    assertThat(meters.counter(PaymentSettlement.FLAGGED_METER, "outcome", "flagged").count())
        .isEqualTo(1);
  }

  @Test
  void otherStatuses_onlyMoveThePayment_andLateOnesAreIgnored() {
    assertThat(settlement.settle(report(PaymentStatus.PROCESSING, 250, orderId)))
        .isEqualTo(Settlement.UPDATED);
    assertThat(settlement.settle(report(PaymentStatus.PROCESSING, 250, orderId)))
        .isEqualTo(Settlement.UNCHANGED);
    settlement.settle(report(PaymentStatus.SUCCEEDED, 250, orderId));

    assertThat(settlement.settle(report(PaymentStatus.REQUIRES_ACTION, 250, orderId)))
        .isEqualTo(Settlement.UNCHANGED);
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  void unknownPayments_areLeftAlone() {
    assertThat(
            settlement.settle(
                new ReportedPayment(
                    "pi_other", PaymentStatus.SUCCEEDED, 250, TOTAL.currency(), Map.of())))
        .isEqualTo(Settlement.UNKNOWN);

    verify(payments, never()).saveAndFlush(any());
  }

  private void order(boolean awaitingPayment) {
    order(OrderStatus.PENDING, awaitingPayment);
  }

  private void order(OrderStatus status, boolean awaitingPayment) {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.empty(),
                    status,
                    true,
                    awaitingPayment,
                    TOTAL)));
  }

  private ReportedPayment report(PaymentStatus status, long amount, UUID order) {
    return new ReportedPayment(
        "pi_1",
        status,
        amount,
        TOTAL.currency(),
        Map.of(
            PaymentVerification.TENANT_ID, tenantId.toString(),
            PaymentVerification.ORDER_ID, order.toString(),
            PaymentVerification.LOCATION_ID, locationId.toString()));
  }

  private AuditEvent audited() {
    ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(event.capture());
    return event.getValue();
  }
}

package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.payment.application.RefundSettlement.Outcome;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundSource;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees.FeeReturn;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class RefundSettlementTest {

  private final UUID line = UUID.randomUUID();
  private final RefundRepository refunds = mock(RefundRepository.class);
  private final PayableOrders orders = mock(PayableOrders.class);
  private final CouponUsage coupons = mock(CouponUsage.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripeApplicationFees fees = mock(StripeApplicationFees.class);
  private final TillLedger ledgers = mock(TillLedger.class);
  private final PaymentSettlement flags = mock(PaymentSettlement.class);
  private final RefundSettlement settlement =
      new RefundSettlement(refunds, payments, fees, orders, coupons, flags, ledgers, events);

  @Test
  void success_recordsTheMoneyOnTheOrderOnce_andReleasesTheCouponOfFullRefunds() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    ReportedRefund report = report(refund, RefundStatus.SUCCEEDED, null);

    assertThat(settlement.settle(report)).isEqualTo(Outcome.SUCCEEDED);
    assertThat(settlement.settle(report)).isEqualTo(Outcome.UNCHANGED);

    assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
    assertThat(refund.getExternalId()).contains("re_1");
    verify(orders, times(1)).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of());
    verify(coupons).release(refund.getOrderId());
    verify(events)
        .publishEvent(
            new RefundSucceeded(
                refund.getId(),
                refund.getOrderId(),
                refund.getLocationId(),
                refund.getAmount(),
                true));
    assertThat(audits()).containsExactly("REFUND_SUCCEEDED");
  }

  @Test
  void settling_takesTheOrdersPaymentLock_beforeItChangesTheRefund() {
    // A refund request checks what is left under this lock, so settlement must not change the
    // order's settled total or its pending refunds while a request holds it (KAN-259).
    Refund refund = stored(RefundKind.FULL, Map.of(), true);

    settlement.settle(report(refund, RefundStatus.SUCCEEDED, null));

    InOrder order = inOrder(payments, orders);
    order
        .verify(payments)
        .findFirstByOrderIdAndStatusOrderByAttemptDesc(
            refund.getOrderId(), PaymentStatus.SUCCEEDED);
    order.verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of());
  }

  @Test
  void partialSuccess_keepsTheCouponUse_andPassesTheUnits() {
    Refund refund = stored(RefundKind.ITEMS, Map.of(line, 1), false);
    when(refunds.findById(refund.getId())).thenReturn(Optional.empty());
    when(refunds.findByExternalId("re_1")).thenReturn(Optional.of(refund));

    assertThat(settlement.settle(report(refund, RefundStatus.SUCCEEDED, null)))
        .isEqualTo(Outcome.SUCCEEDED);

    verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of(line, 1));
    verify(coupons, never()).release(any());
  }

  @Test
  void quotedAsFull_butPendingRefundFailed_isNotPaidBackInFullAtSettlement() {
    // Quoted as full because a pending refund was counted; that refund failed, so only this
    // 4.00 of 10.00 has settled (KAN-256).
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    settledTotalReachesOrderTotal(refund, false);

    assertThat(settlement.settle(report(refund, RefundStatus.SUCCEEDED, null)))
        .isEqualTo(Outcome.SUCCEEDED);

    assertThat(refund.isPaidBackInFull()).isFalse();
    verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of());
    verify(coupons, never()).release(any());
  }

  @Test
  void quotedAsPartial_butSettledTotalReachesTheOrderTotal_isPaidBackInFull() {
    Refund refund = stored(RefundKind.AMOUNT, Map.of(), false);
    settledTotalReachesOrderTotal(refund, true);

    assertThat(settlement.settle(report(refund, RefundStatus.SUCCEEDED, null)))
        .isEqualTo(Outcome.SUCCEEDED);

    assertThat(refund.isPaidBackInFull()).isTrue();
    verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of());
    verify(coupons).release(refund.getOrderId());
  }

  @Test
  void failure_leavesTheOrder_andIsAuditedOnce() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    ReportedRefund report = report(refund, RefundStatus.FAILED, "lost_or_stolen_card");

    assertThat(settlement.settle(report)).isEqualTo(Outcome.FAILED);
    assertThat(settlement.settle(report)).isEqualTo(Outcome.UNCHANGED);

    assertThat(refund.getFailureReason()).contains("lost_or_stolen_card");
    verify(orders, never()).recordRefund(any(), any(), any());
    ArgumentCaptor<String> told = ArgumentCaptor.forClass(String.class);
    verify(flags).refundFailed(eq(refund.getPaymentId()), told.capture());
    assertThat(told.getValue())
        .contains(refund.getAmount().amount().toPlainString(), "lost_or_stolen_card")
        .contains(refund.getId().toString())
        .doesNotContain("\n")
        .hasSizeLessThan(500);
    assertThat(audits()).containsExactly("REFUND_FAILED");
  }

  /** A refund Stripe refuses never left, so it no longer counts as on its way back (KAN-334). */
  @Test
  void refusal_failsThePendingRefundOnce_andTellsStaff() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);

    settlement.refused(refund.getId(), "charge_disputed");
    settlement.refused(refund.getId(), "charge_disputed");

    assertThat(refund.getStatus()).isEqualTo(RefundStatus.FAILED);
    assertThat(refund.getFailureReason()).contains("charge_disputed");
    verify(flags, times(1)).refundFailed(eq(refund.getPaymentId()), anyString());
    verify(orders, never()).recordRefund(any(), any(), any());
    assertThat(audits()).containsExactly("REFUND_FAILED");
  }

  /** Staff are never told to pay money back that may have gone back already (KAN-334). */
  @ParameterizedTest
  @CsvSource({
    "charge_already_refunded, already went back",
    "charge_disputed, while the dispute is open",
    "resource_missing, pay them back another way"
  })
  void refusal_tellsStaffWhatToDo_forItsReason(String code, String advice) {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);

    settlement.refused(refund.getId(), code);

    ArgumentCaptor<String> told = ArgumentCaptor.forClass(String.class);
    verify(flags).refundFailed(eq(refund.getPaymentId()), told.capture());
    assertThat(told.getValue()).contains(code, advice);
    if (!"resource_missing".equals(code)) {
      assertThat(told.getValue()).doesNotContain("does not have the money");
    }
  }

  /** The refund's id alone, copied into another refund's metadata, settles nothing (KAN-334). */
  @Test
  void reportsOfAnotherPaymentAmountOrProviderRefund_changeNothing() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    Payment paid =
        Payment.stripe(
            refund.getOrderId(),
            refund.getLocationId(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            refund.getAmount());
    when(payments.findById(refund.getPaymentId())).thenReturn(Optional.of(paid));
    Money other = refund.getAmount().plus(Money.of("0.01", "USD"));

    assertThat(settlement.settle(charged(refund, "re_1", "pi_2", refund.getAmount())))
        .isEqualTo(Outcome.MISMATCHED);
    assertThat(settlement.settle(charged(refund, "re_1", "pi_1", other)))
        .isEqualTo(Outcome.MISMATCHED);
    assertThat(refund.getStatus()).isEqualTo(RefundStatus.PENDING);
    assertThat(refund.getExternalId()).isEmpty();

    assertThat(settlement.settle(charged(refund, "re_1", "pi_1", refund.getAmount())))
        .isEqualTo(Outcome.SUCCEEDED);
    assertThat(settlement.settle(charged(refund, "re_2", "pi_1", refund.getAmount())))
        .isEqualTo(Outcome.MISMATCHED);
    assertThat(refund.getExternalId()).contains("re_1");
    verify(orders, times(1)).recordRefund(any(), any(), any());
  }

  private static ReportedRefund charged(
      Refund refund, String externalId, String paymentIntentId, Money amount) {
    return new ReportedRefund(
        Optional.of(refund.getId()),
        externalId,
        RefundStatus.SUCCEEDED,
        Optional.empty(),
        Optional.of(new ReportedRefund.Charged(paymentIntentId, "ch_1", amount)));
  }

  @Test
  void failureAfterSuccess_isAuditedForStaff() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    settlement.settle(report(refund, RefundStatus.SUCCEEDED, null));

    assertThat(settlement.settle(report(refund, RefundStatus.FAILED, null)))
        .isEqualTo(Outcome.FAILED);

    assertThat(audits()).containsExactly("REFUND_SUCCEEDED", "REFUND_FAILED_AFTER_SUCCESS");
  }

  @Test
  void pending_onlyKeepsStripesId() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);

    assertThat(settlement.settle(report(refund, RefundStatus.PENDING, null)))
        .isEqualTo(Outcome.UNCHANGED);

    assertThat(refund.getStatus()).isEqualTo(RefundStatus.PENDING);
    assertThat(refund.getExternalId()).contains("re_1");
    verify(refunds).saveAndFlush(refund);
  }

  @Test
  void refundsMadeElsewhere_areUnknown() {
    when(refunds.findByExternalId("re_9")).thenReturn(Optional.empty());

    assertThat(
            settlement.settle(
                new ReportedRefund(
                    Optional.empty(), "re_9", RefundStatus.SUCCEEDED, Optional.empty())))
        .isEqualTo(Outcome.UNKNOWN);
    verify(refunds, never()).saveAndFlush(any());
  }

  @Test
  void aRefundMadeInTheStripeDashboard_isRecordedOnce_andReturnsTheFeeShare() {
    Payment payment = payment();
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));
    when(orders.refundable(payment.getOrderId()))
        .thenReturn(Optional.of(refundable(Money.of("10", "USD"), Money.of("0", "USD"))));
    // 4.00 settled of a 10.00 order: the order does not report full repayment (KAN-256).
    when(orders.recordRefund(payment.getOrderId(), Money.of("4", "USD"), Map.of()))
        .thenReturn(false);
    when(fees.returnShare("ch_1", "re_7", 400, 1000))
        .thenReturn(new FeeReturn(40, Optional.of("fr_1")));
    List<Refund> saved = new ArrayList<>();
    when(refunds.saveAndFlush(any()))
        .thenAnswer(call -> {
          Refund refund = withId(call.getArgument(0));
          saved.add(refund);
          when(refunds.findByExternalId("re_7")).thenReturn(Optional.of(refund));
          return refund;
        });
    when(refunds.findByExternalId("re_7")).thenReturn(Optional.empty());
    ReportedRefund report = dashboard(RefundStatus.SUCCEEDED, "4");

    assertThat(settlement.settle(report)).isEqualTo(Outcome.SUCCEEDED);
    assertThat(settlement.settle(report)).isEqualTo(Outcome.UNCHANGED);

    Refund refund = saved.getFirst();
    assertThat(refund.getSource()).isEqualTo(RefundSource.STRIPE_DASHBOARD);
    assertThat(refund.getRequestedBy()).isEmpty();
    assertThat(refund.getAmount()).isEqualTo(Money.of("4", "USD"));
    assertThat(refund.isPaidBackInFull()).isFalse();
    assertThat(refund.getFeeReturned()).isEqualTo(Money.of("0.40", "USD"));
    verify(fees, times(1)).returnShare("ch_1", "re_7", 400, 1000);
    verify(orders, times(1)).recordRefund(payment.getOrderId(), Money.of("4", "USD"), Map.of());
    verify(events)
        .publishEvent(
            new RefundSucceeded(
                refund.getId(),
                payment.getOrderId(),
                payment.getLocationId(),
                Money.of("4", "USD"),
                false));
    assertThat(audits()).containsExactly("REFUND_MADE_IN_STRIPE", "REFUND_SUCCEEDED");
  }

  @Test
  void aStripeDashboardRefundOfWhatIsLeft_paysTheCustomerBackInFull() {
    Payment payment = payment();
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
    when(payments.findById(payment.getId())).thenReturn(Optional.of(payment));
    when(orders.refundable(payment.getOrderId()))
        .thenReturn(Optional.of(refundable(Money.of("10", "USD"), Money.of("6", "USD"))));
    // The settled total reaches the 10.00 order total, so the order reports full repayment
    // at settlement and the coupon use goes back (KAN-256).
    when(orders.recordRefund(payment.getOrderId(), Money.of("4", "USD"), Map.of()))
        .thenReturn(true);
    when(fees.returnShare(any(), any(), anyLong(), anyLong())).thenReturn(FeeReturn.NONE);
    when(refunds.findByExternalId("re_7")).thenReturn(Optional.empty());
    when(refunds.saveAndFlush(any())).thenAnswer(call -> withId(call.getArgument(0)));

    assertThat(settlement.settle(dashboard(RefundStatus.SUCCEEDED, "4")))
        .isEqualTo(Outcome.SUCCEEDED);

    verify(orders).recordRefund(payment.getOrderId(), Money.of("4", "USD"), Map.of());
    verify(coupons).release(payment.getOrderId());
  }

  @Test
  void failedOrUnmatchedStripeRefunds_areNotRecorded() {
    when(refunds.findByExternalId("re_7")).thenReturn(Optional.empty());
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.empty());

    assertThat(settlement.settle(dashboard(RefundStatus.FAILED, "4"))).isEqualTo(Outcome.UNKNOWN);
    assertThat(settlement.settle(dashboard(RefundStatus.SUCCEEDED, "4")))
        .isEqualTo(Outcome.UNKNOWN);

    verify(refunds, never()).saveAndFlush(any());
    verify(fees, never()).returnShare(any(), any(), anyLong(), anyLong());
  }

  @Test
  void aPendingStripeRefund_waitsForStripesNextReport_andReturnsNoFeeYet() {
    when(refunds.findByExternalId("re_7")).thenReturn(Optional.empty());

    assertThat(settlement.settle(dashboard(RefundStatus.PENDING, "4"))).isEqualTo(Outcome.UNKNOWN);

    verify(payments, never()).findByExternalId(any());
    verify(refunds, never()).saveAndFlush(any());
    verify(fees, never()).returnShare(any(), any(), anyLong(), anyLong());
  }

  @Test
  void aStripeRefundOfAnOrderThatCannotBeRefundedHere_isLeftAlone() {
    Payment payment = payment();
    when(refunds.findByExternalId("re_7")).thenReturn(Optional.empty());
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
    when(orders.refundable(payment.getOrderId())).thenReturn(Optional.empty());

    assertThat(settlement.settle(dashboard(RefundStatus.SUCCEEDED, "4")))
        .isEqualTo(Outcome.UNKNOWN);

    verify(refunds, never()).saveAndFlush(any());
    verify(fees, never()).returnShare(any(), any(), anyLong(), anyLong());
  }

  @Test
  void aStripeRefundWhoseFeeReturnFails_isNotSaved_soStripesRetryTriesAgain() {
    Payment payment = payment();
    when(refunds.findByExternalId("re_7")).thenReturn(Optional.empty());
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
    when(orders.refundable(payment.getOrderId()))
        .thenReturn(Optional.of(refundable(Money.of("10", "USD"), Money.of("0", "USD"))));
    when(fees.returnShare(any(), any(), anyLong(), anyLong()))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "Stripe is down"));

    assertThatThrownBy(() -> settlement.settle(dashboard(RefundStatus.SUCCEEDED, "4")))
        .isInstanceOf(DomainException.class);

    verify(refunds, never()).saveAndFlush(any());
    verify(orders, never()).recordRefund(any(), any(), any());
  }

  private static ReportedRefund dashboard(RefundStatus status, String amount) {
    return new ReportedRefund(
        Optional.empty(),
        "re_7",
        status,
        Optional.empty(),
        Optional.of(new ReportedRefund.Charged("pi_1", "ch_1", Money.of(amount, "USD"))));
  }

  private static RefundableOrder refundable(Money total, Money refunded) {
    return new RefundableOrder(
        total, Money.of("0", "USD"), Money.of("0", "USD"), total, refunded, List.of());
  }

  private static Refund withId(Refund refund) {
    if (refund.getId() == null) {
      ReflectionTestUtils.setField(refund, "id", UUID.randomUUID());
    }
    return refund;
  }

  private static Payment payment() {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("10", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    return payment;
  }

  private Refund stored(RefundKind kind, Map<UUID, Integer> units, boolean full) {
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("10", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    Refund refund =
        Refund.request(
            payment,
            kind,
            new Refund.Request(Money.of("4", "USD"), units, full, "Cold", UUID.randomUUID()));
    ReflectionTestUtils.setField(refund, "id", UUID.randomUUID());
    when(refunds.findById(refund.getId())).thenReturn(Optional.of(refund));
    // A 4.00 refund of a 10.00 order: the order reports full only when its settled total
    // reaches 10.00 (KAN-256).
    settledTotalReachesOrderTotal(refund, full);
    return refund;
  }

  private void settledTotalReachesOrderTotal(Refund refund, boolean full) {
    when(orders.recordRefund(refund.getOrderId(), refund.getAmount(), refund.getUnits()))
        .thenReturn(full);
  }

  private static ReportedRefund report(Refund refund, RefundStatus status, String why) {
    return new ReportedRefund(
        Optional.of(refund.getId()), "re_1", status, Optional.ofNullable(why));
  }

  private List<String> audits() {
    ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
    verify(events, atLeast(0)).publishEvent(published.capture());
    return published.getAllValues().stream()
        .filter(AuditEvent.class::isInstance)
        .map(event -> ((AuditEvent) event).action())
        .toList();
  }
}

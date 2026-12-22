package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.payment.application.RefundSettlement.Outcome;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class RefundSettlementTest {

  private final UUID line = UUID.randomUUID();
  private final RefundRepository refunds = mock(RefundRepository.class);
  private final PayableOrders orders = mock(PayableOrders.class);
  private final CouponUsage coupons = mock(CouponUsage.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final RefundSettlement settlement =
      new RefundSettlement(refunds, orders, coupons, events);

  @Test
  void success_recordsTheMoneyOnTheOrderOnce_andReleasesTheCouponOfFullRefunds() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    ReportedRefund report = report(refund, RefundStatus.SUCCEEDED, null);

    assertThat(settlement.settle(report)).isEqualTo(Outcome.SUCCEEDED);
    assertThat(settlement.settle(report)).isEqualTo(Outcome.UNCHANGED);

    assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
    assertThat(refund.getExternalId()).contains("re_1");
    verify(orders, times(1)).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of(), true);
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
  void partialSuccess_keepsTheCouponUse_andPassesTheUnits() {
    Refund refund = stored(RefundKind.ITEMS, Map.of(line, 1), false);
    when(refunds.findById(refund.getId())).thenReturn(Optional.empty());
    when(refunds.findByExternalId("re_1")).thenReturn(Optional.of(refund));

    assertThat(settlement.settle(report(refund, RefundStatus.SUCCEEDED, null)))
        .isEqualTo(Outcome.SUCCEEDED);

    verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of(line, 1), false);
    verify(coupons, never()).release(any());
  }

  @Test
  void quotedAsFull_butPendingRefundFailed_isNotPaidBackInFullAtSettlement() {
    // Quoted as full because a pending refund was counted; that refund failed, so only this
    // 4.00 of 10.00 has settled (KAN-256).
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    refundable(refund, "0.00");

    assertThat(settlement.settle(report(refund, RefundStatus.SUCCEEDED, null)))
        .isEqualTo(Outcome.SUCCEEDED);

    assertThat(refund.isPaidBackInFull()).isFalse();
    verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of(), false);
    verify(coupons, never()).release(any());
  }

  @Test
  void quotedAsPartial_butSettledTotalReachesTheOrderTotal_isPaidBackInFull() {
    Refund refund = stored(RefundKind.AMOUNT, Map.of(), false);
    refundable(refund, "6.00");

    assertThat(settlement.settle(report(refund, RefundStatus.SUCCEEDED, null)))
        .isEqualTo(Outcome.SUCCEEDED);

    assertThat(refund.isPaidBackInFull()).isTrue();
    verify(orders).recordRefund(refund.getOrderId(), refund.getAmount(), Map.of(), true);
    verify(coupons).release(refund.getOrderId());
  }

  @Test
  void failure_leavesTheOrder_andIsAuditedOnce() {
    Refund refund = stored(RefundKind.FULL, Map.of(), true);
    ReportedRefund report = report(refund, RefundStatus.FAILED, "lost_or_stolen_card");

    assertThat(settlement.settle(report)).isEqualTo(Outcome.FAILED);
    assertThat(settlement.settle(report)).isEqualTo(Outcome.UNCHANGED);

    assertThat(refund.getFailureReason()).contains("lost_or_stolen_card");
    verify(orders, never()).recordRefund(any(), any(), any(), anyBoolean());
    assertThat(audits()).containsExactly("REFUND_FAILED");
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
    // A 4.00 refund of a 10.00 order: full only when 6.00 already settled (KAN-256).
    refundable(refund, full ? "6.00" : "0.00");
    return refund;
  }

  private void refundable(Refund refund, String alreadySettled) {
    when(orders.refundable(refund.getOrderId()))
        .thenReturn(
            Optional.of(
                new RefundableOrder(
                    Money.of("10.00", "USD"),
                    Money.of("0.00", "USD"),
                    Money.of("0.00", "USD"),
                    Money.of("10.00", "USD"),
                    Money.of(alreadySettled, "USD"),
                    List.of())));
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

package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.DisputeOpened;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Dispute;
import dev.manish.dishpatch.payment.domain.DisputeOutcome;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.infrastructure.DisputeRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees.FeeReturn;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class DisputesTest {

  private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");

  private final DisputeRepository disputes = mock(DisputeRepository.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final StripeApplicationFees fees = mock(StripeApplicationFees.class);
  private final PayableOrders orders = mock(PayableOrders.class);
  private final LoyaltyOrders loyalty = mock(LoyaltyOrders.class);
  private final List<Object> published = new ArrayList<>();
  private final Map<String, Dispute> stored = new HashMap<>();
  private final Disputes service =
      new Disputes(
          disputes,
          payments,
          settlement,
          fees,
          orders,
          loyalty,
          (ApplicationEventPublisher) published::add,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private Payment payment;

  @BeforeEach
  void storePayment() {
    payment =
        Payment.stripe(
            UUID.randomUUID(),
            UUID.randomUUID(),
            1,
            "pi_1",
            PaymentStatus.SUCCEEDED,
            Money.of("40.00", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.of(payment));
    when(disputes.findByExternalId(any()))
        .thenAnswer(call -> Optional.ofNullable(stored.get(call.<String>getArgument(0))));
    when(disputes.saveAndFlush(any()))
        .thenAnswer(call -> {
          Dispute dispute = call.getArgument(0);
          if (dispute.getId() == null) {
            ReflectionTestUtils.setField(dispute, "id", UUID.randomUUID());
          }
          stored.put(dispute.getExternalId(), dispute);
          return dispute;
        });
  }

  @Test
  void aNewDispute_isRecorded_andFlagsThePayment() {
    assertThat(service.report(reported(DisputeStatus.NEEDS_RESPONSE))).isTrue();

    assertThat(stored.get("dp_1").getStatus()).isEqualTo(DisputeStatus.NEEDS_RESPONSE);
    verify(settlement).dispute("pi_1", "fraudulent");
    verifyNoInteractions(fees);
  }

  @Test
  void laterStages_updateTheDispute_withoutFlaggingAgain() {
    service.report(reported(DisputeStatus.NEEDS_RESPONSE));

    service.report(reported(DisputeStatus.UNDER_REVIEW));

    assertThat(stored.get("dp_1").getStatus()).isEqualTo(DisputeStatus.UNDER_REVIEW);
    verify(settlement).dispute("pi_1", "fraudulent");
    assertThat(published)
        .filteredOn(AuditEvent.class::isInstance)
        .extracting(event -> ((AuditEvent) event).action())
        .contains("DISPUTE_UPDATED");
  }

  @Test
  void aNewDispute_isAnnouncedOnce_howeverOftenItIsReported() {
    service.report(reported(DisputeStatus.NEEDS_RESPONSE));
    service.report(reported(DisputeStatus.NEEDS_RESPONSE));
    service.report(reported(DisputeStatus.UNDER_REVIEW));

    assertThat(published)
        .filteredOn(DisputeOpened.class::isInstance)
        .containsExactly(new DisputeOpened(stored.get("dp_1").getId()));
  }

  @Test
  void aDisputeFirstHeardOfOnceItIsOver_isNotAnnounced() {
    service.report(reported(DisputeStatus.WON));

    assertThat(published).noneMatch(DisputeOpened.class::isInstance);
  }

  @Test
  void aLostDispute_returnsWhatIsLeftOfTheFee_once() {
    when(fees.returnDisputeShare(eq("ch_1"), eq("dp_1"), anyLong(), anyLong()))
        .thenReturn(new FeeReturn(63, Optional.of("fr_1")));
    service.report(reported(DisputeStatus.UNDER_REVIEW));

    service.report(reported(DisputeStatus.LOST));
    service.report(reported(DisputeStatus.LOST));

    Dispute dispute = stored.get("dp_1");
    assertThat(dispute.getOutcome()).contains(DisputeOutcome.LOST);
    assertThat(dispute.getFeeReturned()).isEqualTo(Money.of("0.63", "USD"));
    assertThat(dispute.getFeeRefundId()).contains("fr_1");
    verify(fees).returnDisputeShare(eq("ch_1"), eq("dp_1"), anyLong(), anyLong());
    assertThat(published)
        .filteredOn(AuditEvent.class::isInstance)
        .extracting(event -> ((AuditEvent) event).action())
        .contains("DISPUTE_FEE_RETURNED");
  }

  @Test
  void aLostPartOfThePayment_returnsTheFeeInProportion() {
    when(fees.returnDisputeShare(any(), any(), anyLong(), anyLong())).thenReturn(FeeReturn.NONE);

    service.report(
        new ReportedDispute(
            "dp_1",
            "pi_1",
            "ch_1",
            50,
            Currency.getInstance("USD"),
            "fraudulent",
            DisputeStatus.LOST,
            Optional.empty()));

    verify(fees).returnDisputeShare("ch_1", "dp_1", 50, payment.getAmount().minorUnits());
  }

  @Test
  void aLostDisputeOfPaymentsThatCountForNothing_keepsWhatTheOrderEarned() {
    when(fees.returnDisputeShare(any(), any(), anyLong(), anyLong())).thenReturn(FeeReturn.NONE);
    payment.countsForNothing();

    service.report(reported(DisputeStatus.LOST));

    verifyNoInteractions(loyalty, orders);
  }

  @Test
  void aLostDispute_countsAsRefunded_andLeavesSpentPointsSpent() {
    Money total = Money.of("80.00", "USD");
    Money none = Money.zero(total.currency());
    when(orders.recordLostDispute(any(), any()))
        .thenReturn(
            Optional.of(
                new RefundableOrder(
                    total, none, none, total, Money.of("40.00", "USD"), List.of())));
    when(fees.returnDisputeShare(eq("ch_1"), eq("dp_1"), anyLong(), anyLong()))
        .thenReturn(FeeReturn.NONE);
    service.report(reported(DisputeStatus.UNDER_REVIEW));
    verifyNoInteractions(loyalty);

    service.report(reported(DisputeStatus.LOST));

    service.report(reported(DisputeStatus.LOST));

    // The order counts the money once, and its points go back by the same share.
    verify(orders).recordLostDispute(payment.getOrderId(), stored.get("dp_1").getAmount());
    verify(loyalty)
        .refund(
            payment.getOrderId(),
            stored.get("dp_1").getId(),
            new BigDecimal("0.5000000000"),
            false);
  }

  @Test
  void aLostDisputeWithNothingLeft_returnsNothing() {
    when(fees.returnDisputeShare(eq("ch_1"), eq("dp_1"), anyLong(), anyLong()))
        .thenReturn(FeeReturn.NONE);

    service.report(reported(DisputeStatus.LOST));

    Dispute dispute = stored.get("dp_1");
    assertThat(dispute.getFeeReturned()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(dispute.getFeeRefundId()).isEmpty();
    assertThat(dispute.owesFee()).isFalse();
  }

  @Test
  void wonDisputesAndClosedInquiries_keepTheFee() {
    service.report(reported(DisputeStatus.WON));
    service.report(
        new ReportedDispute(
            "dp_2",
            "pi_1",
            "ch_1",
            4000,
            Currency.getInstance("USD"),
            "fraudulent",
            DisputeStatus.WARNING_CLOSED,
            Optional.empty()));

    verifyNoInteractions(loyalty);
    assertThat(stored.get("dp_1").getOutcome()).contains(DisputeOutcome.WON);
    assertThat(stored.get("dp_2").getOutcome()).contains(DisputeOutcome.CLOSED);
    verifyNoInteractions(fees);
  }

  @Test
  void whenStripeCannotReturnTheFee_theReportFails_soItIsTriedAgain() {
    when(fees.returnDisputeShare(eq("ch_1"), eq("dp_1"), anyLong(), anyLong()))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "down"));

    assertThatThrownBy(() -> service.report(reported(DisputeStatus.LOST)))
        .isInstanceOf(DomainException.class);

    verify(disputes, never()).saveAndFlush(any());
  }

  @Test
  void disputesOfPaymentsNotStoredHere_areUnknown() {
    when(payments.findByExternalId("pi_1")).thenReturn(Optional.empty());

    assertThat(service.report(reported(DisputeStatus.LOST))).isFalse();

    verifyNoInteractions(fees, settlement);
    verify(disputes, never()).saveAndFlush(any());
  }

  @Test
  void list_showsAnOrdersDisputes_onlyToStaffAtItsLocation() {
    service.report(reported(DisputeStatus.NEEDS_RESPONSE));
    UUID orderId = payment.getOrderId();
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    payment.getLocationId(),
                    "MS-1",
                    Optional.empty(),
                    OrderStatus.PREPARING,
                    true,
                    false,
                    Money.of("40.00", "USD"))));
    when(disputes.findByOrderIdOrderByCreatedAtAscIdAsc(any(), any()))
        .thenReturn(List.copyOf(stored.values()));
    UUID user = UUID.randomUUID();

    assertThat(service.list(orderId, StaffMember.at(user, Set.of(payment.getLocationId()))))
        .singleElement()
        .satisfies(view -> {
          assertThat(view.externalId()).isEqualTo("dp_1");
          assertThat(view.amount()).isEqualTo(Money.of("40.00", "USD"));
        });
    assertThatThrownBy(() -> service.list(orderId, StaffMember.at(user, Set.of(UUID.randomUUID()))))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
  }

  private static ReportedDispute reported(DisputeStatus status) {
    return new ReportedDispute(
        "dp_1",
        "pi_1",
        "ch_1",
        4000,
        Currency.getInstance("USD"),
        "fraudulent",
        status,
        Optional.empty());
  }
}

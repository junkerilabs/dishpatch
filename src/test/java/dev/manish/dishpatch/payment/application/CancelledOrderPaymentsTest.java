package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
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
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class CancelledOrderPaymentsTest {

  private static final Money TOTAL = Money.of("2.50", "USD");
  private static final Instant NOW = Instant.parse("2026-12-22T16:00:00Z");

  private final UUID orderId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final PayableOrders orders = mock(PayableOrders.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final StripePaymentIntents stripe = mock(StripePaymentIntents.class);
  private final PaymentSettlement settlement = mock(PaymentSettlement.class);
  private final RefundRequests refunds = mock(RefundRequests.class);
  private final ReaderPayments readers = mock(ReaderPayments.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final CancelledOrderPayments service =
      new CancelledOrderPayments(
          orders,
          payments,
          stripe,
          settlement,
          refunds,
          readers,
          events,
          Clock.fixed(NOW, ZoneOffset.UTC),
          mock(PlatformTransactionManager.class));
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
  void openIntents_areCancelled_soTheyCanNoLongerBePaid() {
    order(OrderStatus.CANCELLED, true);
    payments(payment(1, PaymentStatus.REQUIRES_PAYMENT_METHOD));
    when(stripe.retrieve(locationId, "pi_1"))
        .thenReturn(Optional.of(intent("pi_1", PaymentStatus.REQUIRES_PAYMENT_METHOD)));
    Intent cancelled = intent("pi_1", PaymentStatus.CANCELED);
    when(stripe.cancel(locationId, "pi_1")).thenReturn(cancelled);

    assertThat(service.settle(orderId)).isEmpty();

    verify(settlement).settle(cancelled.payment());
    verify(refunds).refundCancelled(orderId);
  }

  @Test
  void intentsAlreadyEnded_areNotAskedAbout() {
    order(OrderStatus.CANCELLED, true);
    payments(payment(1, PaymentStatus.CANCELED), payment(2, PaymentStatus.SUCCEEDED));

    service.settle(orderId);

    verify(stripe, never()).retrieve(any(), anyString());
    verify(stripe, never()).cancel(any(), anyString());
    verify(refunds).refundCancelled(orderId);
  }

  @Test
  void anIntentPaidJustBeforeTheCancel_isRecorded_andGivenBack() {
    order(OrderStatus.CANCELLED, true);
    payments(payment(1, PaymentStatus.REQUIRES_ACTION));
    Intent paid = intent("pi_1", PaymentStatus.SUCCEEDED);
    when(stripe.retrieve(locationId, "pi_1")).thenReturn(Optional.of(paid));
    RefundView refund = mock(RefundView.class);
    when(refunds.refundCancelled(orderId)).thenReturn(Optional.of(refund));

    assertThat(service.settle(orderId)).contains(refund);

    verify(settlement).settle(paid.payment());
    verify(stripe, never()).cancel(any(), anyString());
  }

  @Test
  void anIntentStillGoingThrough_isLeftToItsWebhook() {
    order(OrderStatus.CANCELLED, true);
    payments(payment(1, PaymentStatus.REQUIRES_PAYMENT_METHOD));
    Intent processing = intent("pi_1", PaymentStatus.PROCESSING);
    when(stripe.retrieve(locationId, "pi_1")).thenReturn(Optional.of(processing));

    service.settle(orderId);

    verify(settlement).settle(processing.payment());
    verify(stripe, never()).cancel(any(), anyString());
  }

  @Test
  void anIntentStripeNoLongerHas_isFlaggedForStaffOnce() {
    order(OrderStatus.CANCELLED, true);
    Payment missing = payment(1, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    ReflectionTestUtils.setField(missing, "id", UUID.randomUUID());
    payments(missing);
    when(payments.findById(missing.getId())).thenReturn(Optional.of(missing));
    when(stripe.retrieve(locationId, "pi_1")).thenReturn(Optional.empty());

    service.settle(orderId);
    service.settle(orderId);

    assertThat(missing.getFlagReason()).contains(CancelledOrderPayments.MISSING_AT_STRIPE);
    assertThat(missing.getFlaggedAt()).contains(NOW);
    verify(payments).saveAndFlush(missing);
    ArgumentCaptor<AuditEvent> audit = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(audit.capture());
    assertThat(audit.getValue().action()).isEqualTo("PAYMENT_FLAGGED");
    assertThat(audit.getValue().targetId()).isEqualTo(missing.getId().toString());
    verify(settlement, never()).settle(any());
    verify(stripe, never()).cancel(any(), anyString());
  }

  @Test
  void stripeNotAnswering_failsTheTask_soItIsTriedAgain() {
    order(OrderStatus.CANCELLED, true);
    payments(payment(1, PaymentStatus.REQUIRES_PAYMENT_METHOD));
    when(stripe.retrieve(locationId, "pi_1"))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "down"));

    assertThatThrownBy(() -> service.settle(orderId)).isInstanceOf(DomainException.class);

    verify(refunds, never()).refundCancelled(any());
  }

  @Test
  void ordersNoLongerCancelledOrMissing_areLeftAlone() {
    order(OrderStatus.CONFIRMED, true);
    assertThat(service.settle(orderId)).isEmpty();
    assertThat(service.settle(UUID.randomUUID())).isEmpty();

    verify(payments, never()).findByOrderIdOrderByAttemptAsc(any(), any(Limit.class));
    verify(refunds, never()).refundCancelled(any());
  }

  private void order(OrderStatus status, boolean online) {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId, locationId, "MS-1", Optional.empty(), status, online, false, TOTAL)));
  }

  private void payments(Payment... attempts) {
    when(payments.findByOrderIdOrderByAttemptAsc(orderId, Limit.of(100)))
        .thenReturn(List.of(attempts));
  }

  private Payment payment(int attempt, PaymentStatus status) {
    return Payment.stripe(orderId, locationId, attempt, "pi_%d".formatted(attempt), status, TOTAL);
  }

  private static Intent intent(String id, PaymentStatus status) {
    return new Intent(
        new ReportedPayment(id, status, 250, TOTAL.currency(), Map.of()),
        "%s_secret".formatted(id));
  }
}

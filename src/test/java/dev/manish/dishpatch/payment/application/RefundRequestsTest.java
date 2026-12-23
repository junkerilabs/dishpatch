package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundAccounting;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.pricing.RefundErrorCode;
import dev.manish.dishpatch.pricing.RefundPricing;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.util.ReflectionTestUtils;

class RefundRequestsTest {

  private static final Money TOTAL = Money.of("10.00", "USD");

  private final UUID orderId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final UUID lineId = UUID.randomUUID();
  private final PayableOrders orders = mock(PayableOrders.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final RefundRepository refunds = mock(RefundRepository.class);
  private final RefundAccounting accounting = mock(RefundAccounting.class);
  private final IdempotentRequests idempotent = mock(IdempotentRequests.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final List<Refund> stored = new ArrayList<>();
  private final StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(locationId));
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());
  private Payment payment;
  private TenantContext.Scope tenant;

  @BeforeEach
  void paidOrder() {
    tenant = TenantContext.open(UUID.randomUUID());
    order(true, false);
    payment = Payment.stripe(orderId, locationId, 1, "pi_1", PaymentStatus.SUCCEEDED, TOTAL);
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    when(payments.readFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.of(payment));
    when(payments.findFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.of(payment));
    when(orders.refundable(orderId))
        .thenReturn(
            Optional.of(
                new RefundableOrder(
                    Money.of("8.00", "USD"),
                    Money.of("0.00", "USD"),
                    Money.of("0.00", "USD"),
                    TOTAL,
                    Money.of("0.00", "USD"),
                    List.of(new RefundableOrder.Line(lineId, Money.of("4.00", "USD"), 2, 0)))));
    when(refunds.findByOrderIdOrderByCreatedAtAscIdAsc(any(), any(Limit.class))).thenReturn(stored);
    when(accounting.pendingForOrder(any(), any()))
        .thenAnswer(call -> {
          Money pending = Money.zero(java.util.Currency.getInstance("USD"));
          java.util.Map<UUID, Integer> units = new java.util.HashMap<>();
          for (Refund refund : stored) {
            if (refund.getStatus() == dev.manish.dishpatch.payment.domain.RefundStatus.PENDING) {
              pending = pending.plus(refund.getAmount());
              refund.getUnits().forEach((line, count) -> units.merge(line, count, Integer::sum));
            }
          }
          return new RefundAccounting.PendingTotals(pending, units);
        });
    when(refunds.saveAndFlush(any()))
        .thenAnswer(call -> {
          Refund refund = call.getArgument(0);
          ReflectionTestUtils.setField(refund, "id", UUID.randomUUID());
          stored.add(refund);
          return refund;
        });
    when(idempotent.run(any(), any(), any(), any()))
        .thenAnswer(call -> {
          Supplier<?> work = call.getArgument(3);
          return new IdempotentResponse<>(call.getArgument(1), work.get(), false);
        });
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void quote_worksOutTheRefundWithoutRecordingIt() {
    RefundPreview preview = service(null).quote(orderId, ask(RefundKind.FULL), manager);

    assertThat(preview.quote().amount()).isEqualTo(TOTAL);
    assertThat(preview.quote().paidBackInFull()).isTrue();
    assertThat(preview.needsOwner()).isFalse();
    verify(refunds, never()).saveAndFlush(any());
  }

  @Test
  void request_recordsSchedulesAndAuditsPendingRefunds() {
    IdempotentResponse<RefundView> response =
        service(null)
            .request(
                orderId,
                new RefundAsk(RefundKind.AMOUNT, new BigDecimal("3.00"), List.of()),
                "Cold food",
                manager,
                "key-1");

    assertThat(response.status()).isEqualTo(HttpStatusCode.valueOf(202));
    RefundView refund = response.body();
    assertThat(refund.amount()).isEqualByComparingTo("3.00");
    assertThat(refund.kind()).isEqualTo(RefundKind.AMOUNT);
    assertThat(refund.reason()).isEqualTo("Cold food");
    assertThat(refund.requestedBy()).isEqualTo(manager.userId());
    verify(events).publishEvent(any(RefundRecorded.class));
    verify(events).publishEvent(any(AuditEvent.class));
  }

  @Test
  void pendingRefunds_countAsGivenBack() {
    RefundRequests service = service(null);
    service.request(
        orderId,
        new RefundAsk(RefundKind.ITEMS, null, List.of(new RefundPricing.Selection(lineId, 1))),
        "Cold",
        manager,
        "key-1");

    RefundSummary summary = service.summary(orderId, manager);

    assertThat(summary.pending()).isEqualTo(Money.of("4.00", "USD"));
    assertThat(summary.refunded()).isEqualTo(Money.of("0.00", "USD"));
    assertThat(summary.remaining()).isEqualTo(Money.of("6.00", "USD"));
    assertThat(summary.refunds())
        .singleElement()
        .satisfies(view -> assertThat(view.units()).containsEntry(lineId, 1));
    assertRefused(
        () ->
            service.quote(
                orderId,
                new RefundAsk(
                    RefundKind.ITEMS, null, List.of(new RefundPricing.Selection(lineId, 2))),
                manager),
        RefundErrorCode.REFUND_MORE_THAN_LEFT);
  }

  @Test
  void refundsAboveTheLimit_needOwners() {
    RefundRequests service = service(new BigDecimal("5.00"));

    assertThat(service.quote(orderId, ask(RefundKind.FULL), manager).needsOwner()).isTrue();
    assertThat(service.quote(orderId, ask(RefundKind.FULL), owner).needsOwner()).isFalse();
    assertRefused(
        () -> service.request(orderId, ask(RefundKind.FULL), "Cold", manager, "key-1"),
        PaymentErrorCode.REFUND_NEEDS_OWNER);
    assertThat(service.request(orderId, ask(RefundKind.FULL), "Cold", owner, "key-2").body())
        .isNotNull();
  }

  @Test
  void pendingTotalsPastTwoHundredRefunds_stillCountInFull() {
    // 201 pending refunds of 0.01 are aggregated in SQL (KAN-259); the service must use the
    // aggregate, not a truncated list, for what is left.
    when(accounting.pendingForOrder(any(), any()))
        .thenReturn(
            new RefundAccounting.PendingTotals(
                Money.of("2.01", "USD"), java.util.Map.of(lineId, 1)));
    RefundRequests service = service(null);

    RefundSummary summary = service.summary(orderId, manager);
    assertThat(summary.pending()).isEqualTo(Money.of("2.01", "USD"));
    assertThat(summary.remaining()).isEqualTo(Money.of("7.99", "USD"));
    // One of the two units is already pending, so asking for both is refused.
    assertRefused(
        () ->
            service.quote(
                orderId,
                new RefundAsk(
                    RefundKind.ITEMS, null, List.of(new RefundPricing.Selection(lineId, 2))),
                manager),
        RefundErrorCode.REFUND_MORE_THAN_LEFT);
  }

  @Test
  void managersElsewhere_andMissingOrders_seeNoOrder() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));

    assertRefused(
        () -> service(null).quote(orderId, ask(RefundKind.FULL), elsewhere),
        OrderErrorCode.ORDER_NOT_FOUND);
    assertRefused(() -> service(null).summary(orderId, elsewhere), OrderErrorCode.ORDER_NOT_FOUND);
    when(orders.find(orderId)).thenReturn(Optional.empty());
    assertRefused(
        () -> service(null).quote(orderId, ask(RefundKind.FULL), owner),
        OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void cashAndUnpaidOrders_takeNoCardRefund() {
    order(false, false);
    assertRefused(
        () -> service(null).quote(orderId, ask(RefundKind.FULL), owner),
        PaymentErrorCode.REFUND_NOT_REFUNDABLE);

    order(true, true);
    assertRefused(
        () -> service(null).quote(orderId, ask(RefundKind.FULL), owner),
        PaymentErrorCode.REFUND_NOT_REFUNDABLE);

    order(true, false);
    when(payments.readFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.empty());
    assertRefused(
        () -> service(null).quote(orderId, ask(RefundKind.FULL), owner),
        PaymentErrorCode.REFUND_NOT_REFUNDABLE);
  }

  @Test
  void amountRefunds_needAmounts() {
    assertRefused(
        () -> service(null).quote(orderId, ask(RefundKind.AMOUNT), owner),
        RefundErrorCode.REFUND_NOT_WHOLE_CENTS);
  }

  @Test
  void refundCancelled_givesBackEverythingLeft_asWhoeverCancelled() {
    UUID customer = UUID.randomUUID();
    order(OrderStatus.CANCELLED, true, false);
    when(orders.cancelledBy(orderId)).thenReturn(Optional.of(customer));

    RefundView refund = service(new BigDecimal("1.00")).refundCancelled(orderId).orElseThrow();

    assertThat(refund.kind()).isEqualTo(RefundKind.FULL);
    assertThat(refund.amount()).isEqualByComparingTo("10.00");
    assertThat(refund.reason()).isEqualTo(RefundRequests.CANCELLED_REASON);
    assertThat(refund.requestedBy()).isEqualTo(customer);
    verify(events).publishEvent(any(RefundRecorded.class));
    verify(events).publishEvent(any(AuditEvent.class));
  }

  @Test
  void refundCancelled_twice_givesTheMoneyBackOnce() {
    order(OrderStatus.CANCELLED, true, false);
    when(orders.cancelledBy(orderId)).thenReturn(Optional.of(UUID.randomUUID()));
    RefundRequests service = service(null);

    assertThat(service.refundCancelled(orderId)).isPresent();
    assertThat(service.refundCancelled(orderId)).isEmpty();

    assertThat(stored).hasSize(1);
  }

  @Test
  void refundCancelled_asksForNothing_unlessCancelledCardOrdersHavePaidMoneyLeft() {
    when(orders.cancelledBy(orderId)).thenReturn(Optional.of(UUID.randomUUID()));
    RefundRequests service = service(null);

    // Not cancelled.
    order(OrderStatus.CONFIRMED, true, false);
    assertThat(service.refundCancelled(orderId)).isEmpty();
    // Paid in cash.
    order(OrderStatus.CANCELLED, false, false);
    assertThat(service.refundCancelled(orderId)).isEmpty();
    // Its payment never arrived.
    order(OrderStatus.CANCELLED, true, true);
    assertThat(service.refundCancelled(orderId)).isEmpty();
    // No succeeded payment.
    order(OrderStatus.CANCELLED, true, false);
    when(payments.findFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.empty());
    assertThat(service.refundCancelled(orderId)).isEmpty();
    // No such order.
    assertThat(service.refundCancelled(UUID.randomUUID())).isEmpty();

    verify(refunds, never()).saveAndFlush(any());
  }

  @Test
  void refundCancelled_leavesOrdersTheSystemCancelledToStaff() {
    order(OrderStatus.CANCELLED, true, false);
    when(orders.cancelledBy(orderId)).thenReturn(Optional.empty());

    assertThat(service(null).refundCancelled(orderId)).isEmpty();

    verify(refunds, never()).saveAndFlush(any());
  }

  private RefundRequests service(BigDecimal limit) {
    return new RefundRequests(
        orders,
        payments,
        refunds,
        accounting,
        new RefundPricing(),
        new RefundProperties(limit),
        idempotent,
        events);
  }

  private void order(boolean online, boolean awaiting) {
    order(OrderStatus.CONFIRMED, online, awaiting);
  }

  private void order(OrderStatus status, boolean online, boolean awaiting) {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.empty(),
                    status,
                    online,
                    awaiting,
                    TOTAL)));
  }

  private static RefundAsk ask(RefundKind kind) {
    return new RefundAsk(kind, null, List.of());
  }

  private static void assertRefused(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }
}

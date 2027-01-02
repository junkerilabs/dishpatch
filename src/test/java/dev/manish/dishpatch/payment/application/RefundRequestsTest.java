package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderCanceller;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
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
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.StaffMemberLock;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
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
  private final GiftCardEntryRepository giftCards = mock(GiftCardEntryRepository.class);
  private final ManagedLocations managed = mock(ManagedLocations.class);
  private final IdempotentRequests idempotent = mock(IdempotentRequests.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final StaffMemberLock staffLock = mock(StaffMemberLock.class);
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
    when(refunds.sumRequestedBetween(any(), any(), any(), any(), any()))
        .thenAnswer(call -> sumRequested(call.getArgument(0)));
    when(giftCards.sumPaidOutBetween(any(), any(), any(), any())).thenReturn(BigDecimal.ZERO);
    when(refunds.sumRequestedForOrder(any(), any(), any()))
        .thenAnswer(call -> sumRequested(call.getArgument(1)));
    when(refunds.sumForOrder(any(), any())).thenAnswer(call -> sumWithStatus(call.getArgument(1)));
    when(refunds.sumUnitsForOrder(any(), any()))
        .thenAnswer(call -> {
          Map<UUID, Long> units = new HashMap<>();
          stored.stream()
              .filter(refund -> refund.getStatus() == call.getArgument(1))
              .forEach(refund ->
                  refund
                      .getUnits()
                      .forEach((line, count) -> units.merge(line, (long) count, Long::sum)));
          return units.entrySet().stream()
              .map(entry -> new RefundRepository.LineUnits(entry.getKey(), entry.getValue()))
              .toList();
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
  void splitRefunds_hitTheCumulativeLimit() {
    RefundRequests service = service(new BigDecimal("5.00"));
    RefundAsk three = new RefundAsk(RefundKind.AMOUNT, new BigDecimal("3.00"), List.of());

    assertThat(service.quote(orderId, three, manager).needsOwner()).isFalse();
    service.request(orderId, three, "Cold", manager, "key-1");

    // The pending 3.00 counts, so a second 3.00 split passes 5.00 in total (KAN-254).
    assertThat(service.quote(orderId, three, manager).needsOwner()).isTrue();
    assertRefused(
        () -> service.request(orderId, three, "Cold again", manager, "key-2"),
        PaymentErrorCode.REFUND_NEEDS_OWNER);
    assertThat(service.quote(orderId, three, owner).needsOwner()).isFalse();
    // Each manager request locks the manager's row before summing, so concurrent requests on
    // different orders count one after the other; quotes and owners take no lock.
    verify(staffLock, times(2)).lock(manager.userId());
    verify(staffLock, never()).lock(owner.userId());
  }

  @Test
  void moneyPaidOutOfGiftCards_countsTowardsTheSameDay() {
    when(giftCards.sumPaidOutBetween(eq(manager.userId()), eq("USD"), any(), any()))
        .thenReturn(new BigDecimal("3.00"));
    RefundRequests service = service(new BigDecimal("5.00"));
    RefundAsk three = new RefundAsk(RefundKind.AMOUNT, new BigDecimal("3.00"), List.of());
    RefundAsk two = new RefundAsk(RefundKind.AMOUNT, new BigDecimal("2.00"), List.of());

    assertThat(service.quote(orderId, three, manager).needsOwner()).isTrue();
    assertRefused(
        () -> service.request(orderId, three, "Cold", manager, "key-1"),
        PaymentErrorCode.REFUND_NEEDS_OWNER);
    assertThat(service.quote(orderId, two, manager).needsOwner()).isFalse();
  }

  @Test
  void unsetLimit_bindsToFifty() {
    RefundProperties bound =
        new Binder(new MapConfigurationPropertySource(Map.of()))
            .bindOrCreate("dishpatch.refunds", RefundProperties.class);

    assertThat(bound.ownerApprovalAbove()).isEqualByComparingTo("50.00");
  }

  @Test
  void ownerOverrides_areAudited() {
    RefundRequests service = service(new BigDecimal("5.00"));

    assertRefused(
        () -> service.request(orderId, ask(RefundKind.FULL), "Cold", manager, "key-1"),
        PaymentErrorCode.REFUND_NEEDS_OWNER);
    service.request(orderId, ask(RefundKind.FULL), "Cold", owner, "key-2");

    ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
    verify(events, atLeast(1)).publishEvent(published.capture());
    assertThat(published.getAllValues())
        .filteredOn(AuditEvent.class::isInstance)
        .map(AuditEvent.class::cast)
        .extracting(AuditEvent::action, AuditEvent::outcome)
        .contains(
            tuple("REFUND_OWNER_OVERRIDE", AuditEvent.Outcome.SUCCESS),
            tuple("REFUND_REQUESTED", AuditEvent.Outcome.SUCCESS));
  }

  @Test
  void pendingTotalsPastTwoHundredRefunds_stillCountInFull() {
    // The database sums pending refunds (KAN-259); the service uses those sums, not a list that
    // stops at 200, for what is left.
    when(refunds.sumForOrder(orderId, List.of(RefundStatus.PENDING)))
        .thenReturn(new BigDecimal("2.01"));
    when(refunds.sumUnitsForOrder(orderId, RefundStatus.PENDING))
        .thenReturn(List.of(new RefundRepository.LineUnits(lineId, 1)));
    RefundRequests service = service(null);

    RefundSummary summary = service.summary(orderId, manager);
    assertThat(summary.pending()).isEqualTo(Money.of("2.01", "USD"));
    assertThat(summary.remaining()).isEqualTo(Money.of("7.99", "USD"));
    // One of the line's two units is already pending, so asking for both is refused.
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

  /** Each goes back the way it came, and cash is never sent to the card provider. */
  @Test
  void cashTakenAtTill_goesBackFromTheDrawer_andCardDoesNot() {
    Money none = Money.of("0", "USD");
    when(orders.lockForTill(orderId))
        .thenReturn(
            Optional.of(
                new TillOrder(orderId, locationId, false, true, true, TOTAL, none, none, none)));
    DrawerSession drawer =
        new DrawerSession(
            locationId,
            UUID.randomUUID(),
            Money.of("50", "USD"),
            UUID.randomUUID(),
            Instant.parse("2026-12-29T15:00:00Z"));
    ReflectionTestUtils.setField(drawer, "id", UUID.randomUUID());
    RefundRequests service = service(null);
    assertRefused(
        () -> service.recordInCash(orderId, ask(RefundKind.FULL), "Cold", owner, drawer),
        PaymentErrorCode.REFUND_NOT_REFUNDABLE);

    order(false, false);
    Payment cash = Payment.cash(orderId, TOTAL, TOTAL, UUID.randomUUID(), drawer);
    ReflectionTestUtils.setField(cash, "id", UUID.randomUUID());
    when(payments.findFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED))
        .thenReturn(Optional.of(cash));
    Refund refund = service.recordInCash(orderId, ask(RefundKind.FULL), "Cold", owner, drawer);

    assertThat(refund.getAmount()).isEqualTo(TOTAL);
    assertThat(refund.getDrawerSessionId()).contains(drawer.getId());
    assertThat(refund.getDeviceId()).contains(drawer.getDeviceId());
    verify(events, never()).publishEvent(any(RefundRecorded.class));
    assertRefused(
        () -> service.request(orderId, ask(RefundKind.FULL), "Cold", owner, "key"),
        PaymentErrorCode.REFUND_NOT_REFUNDABLE);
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
    when(orders.cancelledBy(orderId)).thenReturn(Optional.of(new OrderCanceller(customer, false)));

    RefundView refund = service(new BigDecimal("1.00")).refundCancelled(orderId).orElseThrow();

    assertThat(refund.kind()).isEqualTo(RefundKind.FULL);
    assertThat(refund.amount()).isEqualByComparingTo("10.00");
    assertThat(refund.reason()).isEqualTo(RefundRequests.CANCELLED_REASON);
    assertThat(refund.requestedBy()).isEqualTo(customer);
    verify(events).publishEvent(any(RefundRecorded.class));
    verify(events).publishEvent(any(AuditEvent.class));
  }

  /** An operator is none of the restaurant's users, so the refund names them apart (KAN-350). */
  @Test
  void refundCancelled_byOperator_isRecordedAsTheirs() {
    UUID operator = UUID.randomUUID();
    order(OrderStatus.CANCELLED, true, false);
    when(orders.cancelledBy(orderId)).thenReturn(Optional.of(new OrderCanceller(operator, true)));

    RefundView refund = service(new BigDecimal("1.00")).refundCancelled(orderId).orElseThrow();

    assertThat(refund.requestedBy()).isNull();
    assertThat(refund.requestedByOperator()).isEqualTo(operator);
  }

  @Test
  void refundCancelled_twice_givesTheMoneyBackOnce() {
    order(OrderStatus.CANCELLED, true, false);
    when(orders.cancelledBy(orderId))
        .thenReturn(Optional.of(new OrderCanceller(UUID.randomUUID(), false)));
    RefundRequests service = service(null);

    assertThat(service.refundCancelled(orderId)).isPresent();
    assertThat(service.refundCancelled(orderId)).isEmpty();

    assertThat(stored).hasSize(1);
  }

  @Test
  void refundCancelled_asksForNothing_unlessCancelledCardOrdersHavePaidMoneyLeft() {
    when(orders.cancelledBy(orderId))
        .thenReturn(Optional.of(new OrderCanceller(UUID.randomUUID(), false)));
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

  private BigDecimal sumWithStatus(Collection<RefundStatus> statuses) {
    return stored.stream()
        .filter(refund -> statuses.contains(refund.getStatus()))
        .map(refund -> refund.getAmount().amount())
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /** Everyone's when requestedBy is null, as the order-wide sum counts. */
  private BigDecimal sumRequested(UUID requestedBy) {
    return stored.stream()
        .filter(refund ->
            requestedBy == null || refund.getRequestedBy().filter(requestedBy::equals).isPresent())
        .filter(refund -> refund.getStatus() != RefundStatus.FAILED)
        .map(refund -> refund.getAmount().amount())
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private RefundRequests service(BigDecimal limit) {
    RefundProperties limits = new RefundProperties(limit == null ? new BigDecimal("50.00") : limit);
    return new RefundRequests(
        orders,
        payments,
        refunds,
        new RefundPricing(),
        limits,
        idempotent,
        staffLock,
        new GivenBackToday(
            refunds, giftCards, limits, staffLock, managed, orders, Clock.systemUTC()),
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

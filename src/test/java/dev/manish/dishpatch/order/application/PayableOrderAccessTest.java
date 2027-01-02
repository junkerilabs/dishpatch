package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderCanceller;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderRefunded;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;

class PayableOrderAccessTest {

  private final UUID orderId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final UUID customer = UUID.randomUUID();
  private final OrderRepository orders = mock(OrderRepository.class);
  private final OrderStatuses statuses = mock(OrderStatuses.class);
  private final OrderStatusChangeRepository history = mock(OrderStatusChangeRepository.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  private final PayableOrderAccess reader =
      new PayableOrderAccess(orders, statuses, history, events, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void signedInCardOrder_isPayableOnlineByItsCustomer() {
    when(orders.findById(orderId))
        .thenReturn(
            Optional.of(
                saved(
                    OrderFixtures.customerPickupPaidOnline(
                        location, customer, UUID.randomUUID(), "MS-1"))));

    PayableOrder order = reader.find(orderId).orElseThrow();

    assertThat(order.id()).isEqualTo(orderId);
    assertThat(order.locationId()).isEqualTo(location);
    assertThat(order.orderNumber()).isEqualTo("MS-1");
    assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.payableOnline()).isTrue();
    assertThat(order.awaitingPayment()).isTrue();
    assertThat(order.total()).isEqualTo(Money.of("2.50", "USD"));
    assertThat(order.placedBy(customer)).isTrue();
    assertThat(order.placedBy(UUID.randomUUID())).isFalse();
  }

  @Test
  void guestCashAndPaidOrders_readAsSuch() {
    Order guest =
        saved(
            OrderFixtures.guestPickup(
                location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-2"));
    Order cash =
        saved(OrderFixtures.customerDelivery(location, customer, UUID.randomUUID(), "MS-3"));
    Order paid =
        saved(
            OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-4"));
    paid.recordPaymentReceived();
    when(orders.findById(orderId))
        .thenReturn(Optional.of(guest), Optional.of(cash), Optional.of(paid));

    assertThat(reader.find(orderId).orElseThrow().customerId()).isEmpty();
    assertThat(reader.find(orderId).orElseThrow().payableOnline()).isFalse();
    assertThat(reader.find(orderId).orElseThrow().awaitingPayment()).isFalse();
  }

  @Test
  void missingOrders_readAsEmpty() {
    assertThat(reader.find(orderId)).isEmpty();
  }

  /** An order as the repository returns it, with its id. */
  private Order saved(NewOrder order) {
    Order placed = Order.place(order);
    ReflectionTestUtils.setField(placed, "id", orderId);
    return placed;
  }

  @Test
  void markPaid_recordsThePayment() {
    reader.markPaid(orderId);

    verify(statuses).recordPaymentReceived(orderId);
  }

  @Test
  void refundable_carriesTheStoredAmountsAndEachLine() {
    Order order =
        saved(
            OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-9"));
    UUID lineId = UUID.randomUUID();
    ReflectionTestUtils.setField(order.getLines().get(0), "id", lineId);
    when(orders.findById(orderId)).thenReturn(Optional.of(order));

    RefundableOrder refundable = reader.refundable(orderId).orElseThrow();

    assertThat(refundable.total()).isEqualTo(Money.of("2.50", "USD"));
    assertThat(refundable.refunded()).isEqualTo(Money.of("0", "USD"));
    assertThat(refundable.lines())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.lineId()).isEqualTo(lineId);
          assertThat(line.unitPrice()).isEqualTo(Money.of("2.50", "USD"));
          assertThat(line.quantity()).isOne();
          assertThat(line.refundedUnits()).isZero();
        });
    assertThat(reader.refundable(UUID.randomUUID())).isEmpty();
  }

  @Test
  void recordRefund_savesTheRefundedOrder() {
    Order order =
        saved(
            OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-9"));
    order.recordPaymentReceived();
    when(orders.findById(orderId)).thenReturn(Optional.of(order));

    assertThat(reader.recordRefund(orderId, Money.of("1.00", "USD"), Map.of())).isFalse();

    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
    verify(orders).saveAndFlush(order);
    verify(events).publishEvent(new OrderRefunded(orderId, location));
    UUID missing = UUID.randomUUID();
    Money one = Money.of("1.00", "USD");
    assertThatThrownBy(() -> reader.recordRefund(missing, one, Map.of()))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void awaitingPayment_readsTheOldestUnpaidOnlineOrders() {
    Order order =
        saved(
            OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-9"));
    Instant cutoff = Instant.parse("2027-03-15T04:00:00Z");
    when(orders.findAwaitingPaymentPlacedBefore(cutoff, cutoff, cutoff, Limit.of(10)))
        .thenReturn(List.of(order));

    assertThat(reader.awaitingPaymentSince(cutoff, cutoff, cutoff, 10))
        .extracting(PayableOrder::id)
        .containsExactly(orderId);
  }

  @Test
  void cancelUnpaid_cancelsOnlyOrdersStillWaitingForTheirPayment() {
    Order order =
        saved(
            OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-9"));
    when(orders.findById(orderId)).thenReturn(Optional.of(order));

    assertThat(reader.cancelUnpaid(orderId, "never paid")).isTrue();
    verify(statuses).changeBySystem(orderId, OrderStatus.CANCELLED, "never paid");

    order.recordPaymentReceived();
    assertThat(reader.cancelUnpaid(orderId, "never paid")).isFalse();
    UUID missing = UUID.randomUUID();
    assertThatThrownBy(() -> reader.cancelUnpaid(missing, "never paid"))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void startPreparingPaid_movesOnlyPendingPaidOrders_once() {
    Order order =
        saved(
            OrderFixtures.customerPickupPaidOnline(location, customer, UUID.randomUUID(), "MS-9"));
    when(orders.findById(orderId)).thenReturn(Optional.of(order));

    assertThat(reader.startPreparingPaid(orderId, "recovered")).isFalse();

    order.recordPaymentReceived();
    assertThat(reader.startPreparingPaid(orderId, "recovered")).isTrue();
    verify(statuses).changeBySystem(orderId, OrderStatus.PREPARING, "recovered");

    order.moveTo(OrderStatus.PREPARING);
    assertThat(reader.startPreparingPaid(orderId, "recovered")).isFalse();
    verify(statuses, times(1)).changeBySystem(orderId, OrderStatus.PREPARING, "recovered");
    UUID missing = UUID.randomUUID();
    assertThatThrownBy(() -> reader.startPreparingPaid(missing, "recovered"))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void cancelledBy_isWhoeverMadeTheCancellation() {
    UUID staff = UUID.randomUUID();
    when(history.findByOrderIdOrderByChangedAtDescIdDesc(orderId, Limit.of(1)))
        .thenReturn(
            List.of(
                OrderStatusChange.byUser(
                    orderId,
                    OrderStatus.CONFIRMED,
                    OrderStatus.CANCELLED,
                    staff,
                    "Out of stock",
                    Instant.parse("2026-12-22T10:00:00Z"))));

    assertThat(reader.cancelledBy(orderId)).contains(new OrderCanceller(staff, false));
  }

  @Test
  void cancelledBy_isTheManagerWhoApprovedIt() {
    UUID manager = UUID.randomUUID();
    when(history.findByOrderIdOrderByChangedAtDescIdDesc(orderId, Limit.of(1)))
        .thenReturn(
            List.of(
                OrderStatusChange.byUser(
                        orderId,
                        OrderStatus.CONFIRMED,
                        OrderStatus.CANCELLED,
                        UUID.randomUUID(),
                        "",
                        Instant.parse("2026-12-22T10:00:00Z"))
                    .approvedBy(Optional.of(manager))));

    assertThat(reader.cancelledBy(orderId)).contains(new OrderCanceller(manager, false));
  }

  @Test
  void cancelledBy_operatorInsideTheRestaurant_isNamedAsOne() {
    UUID operator = UUID.randomUUID();
    when(history.findByOrderIdOrderByChangedAtDescIdDesc(orderId, Limit.of(1)))
        .thenReturn(
            List.of(
                OrderStatusChange.byOperator(
                    orderId,
                    OrderStatus.CONFIRMED,
                    OrderStatus.CANCELLED,
                    operator,
                    "",
                    Instant.parse("2026-12-22T10:00:00Z"))));

    assertThat(reader.cancelledBy(orderId)).contains(new OrderCanceller(operator, true));
  }

  @Test
  void cancelledBy_isEmptyForTheSystemOrAnOrderNotCancelled() {
    when(history.findByOrderIdOrderByChangedAtDescIdDesc(orderId, Limit.of(1)))
        .thenReturn(
            List.of(
                OrderStatusChange.bySystem(
                    orderId,
                    OrderStatus.PENDING,
                    OrderStatus.CANCELLED,
                    "The online payment never arrived.",
                    Instant.parse("2026-12-22T10:00:00Z"))));
    UUID other = UUID.randomUUID();
    when(history.findByOrderIdOrderByChangedAtDescIdDesc(other, Limit.of(1)))
        .thenReturn(
            List.of(
                OrderStatusChange.byUser(
                    other,
                    OrderStatus.PENDING,
                    OrderStatus.CONFIRMED,
                    UUID.randomUUID(),
                    "",
                    Instant.parse("2026-12-22T10:00:00Z"))));

    assertThat(reader.cancelledBy(orderId)).isEmpty();
    assertThat(reader.cancelledBy(other)).isEmpty();
    assertThat(reader.cancelledBy(UUID.randomUUID())).isEmpty();
  }

  @Test
  void startPreparingPaid_onlyAcceptsAnOrderTheKitchenStartsLater() {
    Order later = paidFor(NOW.plusSeconds(3600));
    when(orders.findById(orderId)).thenReturn(Optional.of(later));
    assertThat(reader.startPreparingPaid(orderId, "recovered")).isTrue();
    verify(statuses).changeBySystem(orderId, OrderStatus.CONFIRMED, "recovered");

    // Recovered after the kitchen had to start: straight to it, like any other order.
    Order due = paidFor(NOW);
    when(orders.findById(orderId)).thenReturn(Optional.of(due));
    assertThat(reader.startPreparingPaid(orderId, "recovered")).isTrue();
    verify(statuses).changeBySystem(orderId, OrderStatus.PREPARING, "recovered");
  }

  private Order paidFor(Instant kitchenAt) {
    Order order =
        saved(
            OrderFixtures.scheduled(
                OrderFixtures.customerPickupPaidOnline(
                    location, customer, UUID.randomUUID(), "MS-12"),
                kitchenAt.plusSeconds(1800),
                kitchenAt));
    order.recordPaymentReceived();
    return order;
  }
}

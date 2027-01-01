package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Properties of the order state machine, checked on random walks from a fixed seed: each walk
 * starts a cash, unpaid online or paid online order and asks for random status changes, customer
 * cancels and payment arrivals, as staff, customers and the payment provider may in any order.
 */
class OrderStatusPropertiesTest {

  private static final int WALKS = 300;
  private static final int STEPS = 12;
  private static final Set<OrderStatus> FINAL =
      EnumSet.of(
          OrderStatus.DELIVERED, OrderStatus.PICKED_UP, OrderStatus.SERVED, OrderStatus.CANCELLED);

  /** The statuses that only orders of another kind have. */
  private static final Map<Fulfillment, Set<OrderStatus>> FOREIGN =
      Map.of(
          Fulfillment.PICKUP,
          EnumSet.of(
              OrderStatus.READY,
              OrderStatus.OUT_FOR_DELIVERY,
              OrderStatus.DELIVERED,
              OrderStatus.SERVED),
          Fulfillment.DELIVERY,
          EnumSet.of(OrderStatus.READY_FOR_PICKUP, OrderStatus.PICKED_UP, OrderStatus.SERVED),
          Fulfillment.FOR_HERE,
          EnumSet.of(
              OrderStatus.READY_FOR_PICKUP,
              OrderStatus.PICKED_UP,
              OrderStatus.OUT_FOR_DELIVERY,
              OrderStatus.DELIVERED));

  private static final Map<OrderStatus, Integer> STEP =
      Map.of(
          OrderStatus.PENDING, 0,
          OrderStatus.CONFIRMED, 1,
          OrderStatus.PREPARING, 2,
          OrderStatus.READY, 3,
          OrderStatus.READY_FOR_PICKUP, 3,
          OrderStatus.OUT_FOR_DELIVERY, 4,
          OrderStatus.DELIVERED, 5,
          OrderStatus.PICKED_UP, 5,
          OrderStatus.SERVED, 5,
          OrderStatus.CANCELLED, 6);

  /** A seed per walk, so a failing walk can be replayed on its own. */
  static Stream<Long> walks() {
    Random seeds = new Random(20261220L);
    return Stream.generate(seeds::nextLong).limit(WALKS);
  }

  /** A move that is taken back leaves the order as it was, its payment included. */
  @ParameterizedTest
  @MethodSource("walks")
  void everyLastMoveTakenBack_leavesTheOrderAsItWas(long seed) {
    Random random = new Random(seed);
    Fulfillment fulfillment = Fulfillment.values()[random.nextInt(Fulfillment.values().length)];
    Order order = start(random, fulfillment);

    for (OrderStatus to : OrderStatus.values()) {
      OrderStatus before = order.getStatus();
      PaymentStatus paid = order.getPaymentStatus();
      if (!OrderTransitions.allowed(fulfillment, before, to)
          || to == OrderStatus.CANCELLED
          || !moves(order, to)) {
        continue;
      }
      boolean undoable = OrderTransitions.undoable(fulfillment, to, before);
      assertThat(undoable).isEqualTo(STEP.get(to) >= 3 && before != OrderStatus.PENDING);
      if (undoable) {
        assertThat(order.undoTo(before)).isEqualTo(to);
        assertThat(order.getStatus()).isEqualTo(before);
        assertThat(order.getPaymentStatus()).isEqualTo(paid);
        order.moveTo(to);
      }
    }
  }

  private static boolean moves(Order order, OrderStatus to) {
    try {
      order.moveTo(to);
      return true;
    } catch (DomainException waitsForItsPayment) {
      return false;
    }
  }

  @ParameterizedTest
  @MethodSource("walks")
  void everyWalkKeepsTheStateMachinesRules(long seed) {
    Random random = new Random(seed);
    Fulfillment fulfillment = Fulfillment.values()[random.nextInt(Fulfillment.values().length)];
    Order order = start(random, fulfillment);

    for (int i = 0; i < STEPS; i++) {
      OrderStatus before = order.getStatus();
      boolean awaitingPayment =
          order.getPaymentMethod() == PaymentMethod.ONLINE
              && order.getPaymentStatus() != PaymentStatus.PAID;
      switch (random.nextInt(6)) {
        case 0 -> order.recordPaymentReceived();
        case 1 -> customerCancel(order, before);
        default -> staffMove(order, fulfillment, before, awaitingPayment, random);
      }
      OrderStatus after = order.getStatus();

      assertThat(STEP.get(after)).isGreaterThanOrEqualTo(STEP.get(before));
      assertThat(FOREIGN.get(fulfillment)).doesNotContain(after);
      if (FINAL.contains(before)) {
        assertThat(after).isEqualTo(before);
      }
      if (awaitingPayment && after != before) {
        assertThat(after).isEqualTo(OrderStatus.CANCELLED);
      }
      if (FINAL.contains(after) && after != OrderStatus.CANCELLED) {
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
      }
    }
    if (FINAL.contains(order.getStatus())) {
      assertThat(OrderTransitions.next(fulfillment, order.getStatus())).isEmpty();
    }
  }

  private static void staffMove(
      Order order,
      Fulfillment fulfillment,
      OrderStatus before,
      boolean awaitingPayment,
      Random random) {
    OrderStatus to = OrderStatus.values()[random.nextInt(OrderStatus.values().length)];
    boolean allowed = OrderTransitions.allowed(fulfillment, before, to);
    try {
      assertThat(order.moveTo(to)).isEqualTo(before);
      assertThat(allowed).isTrue();
      assertThat(awaitingPayment && to != OrderStatus.CANCELLED).isFalse();
      assertThat(order.getStatus()).isEqualTo(to);
    } catch (DomainException refused) {
      assertThat(refused.code())
          .isEqualTo(
              allowed ? OrderErrorCode.ORDER_NOT_PAID : OrderErrorCode.ORDER_STATUS_NOT_ALLOWED);
      assertThat(order.getStatus()).isEqualTo(before);
    }
  }

  private static void customerCancel(Order order, OrderStatus before) {
    try {
      order.cancelForCustomer();
      assertThat(OrderTransitions.customerMayCancel(before)).isTrue();
      assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    } catch (DomainException refused) {
      assertThat(OrderTransitions.customerMayCancel(before)).isFalse();
      assertThat(order.getStatus()).isEqualTo(before);
    }
  }

  private static Order start(Random random, Fulfillment fulfillment) {
    return switch (random.nextInt(3)) {
      case 0 -> OrderStatusScenarioTest.onlineOrder(fulfillment);
      case 1 -> OrderStatusScenarioTest.paidOrder(fulfillment);
      default ->
          switch (fulfillment) {
            case DELIVERY ->
                Order.place(
                    OrderFixtures.customerDelivery(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"));
            case PICKUP -> cashPickup();
            case FOR_HERE ->
                Order.place(
                    OrderFixtures.forHere(
                        OrderFixtures.guestPickup(
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            "MS-1"),
                        "Table 12"));
          };
    };
  }

  /** A guest's pickup order paid in cash when it is collected. */
  static Order cashPickup() {
    NewOrder placed =
        OrderFixtures.guestPickup(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");
    return Order.place(
        new NewOrder(
            placed.locationId(),
            placed.orderNumber(),
            placed.customer(),
            placed.fulfillment(),
            placed.deliveryAddress(),
            PaymentMethod.CASH_ON_PICKUP,
            placed.taxRate(),
            placed.breakdown(),
            OrderFixtures.noFees(placed.breakdown(), PaymentMethod.CASH_ON_PICKUP),
            Optional.empty(),
            placed.lines(),
            placed.coupon(),
            placed.specialInstructions(),
            placed.autoAccept(),
            placed.placedAt(),
            placed.schedule(),
            placed.source(),
            placed.label()));
  }
}

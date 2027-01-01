package dev.manish.dishpatch.order.domain;

import static dev.manish.dishpatch.order.OrderStatus.CANCELLED;
import static dev.manish.dishpatch.order.OrderStatus.CONFIRMED;
import static dev.manish.dishpatch.order.OrderStatus.DELIVERED;
import static dev.manish.dishpatch.order.OrderStatus.OUT_FOR_DELIVERY;
import static dev.manish.dishpatch.order.OrderStatus.PENDING;
import static dev.manish.dishpatch.order.OrderStatus.PICKED_UP;
import static dev.manish.dishpatch.order.OrderStatus.PREPARING;
import static dev.manish.dishpatch.order.OrderStatus.READY;
import static dev.manish.dishpatch.order.OrderStatus.READY_FOR_PICKUP;
import static dev.manish.dishpatch.order.OrderStatus.SERVED;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Every status change an order may make, in one place, drawn in docs/architecture/order-states.md.
 *
 * <p>Staff may skip steps forward, as the legacy system allowed, but never move back, never use a
 * status of the other fulfillment type and never leave a final status. A delivery order cannot be
 * marked delivered before the location accepted it, while a pickup order or one to eat in can be
 * handed over straight away. The golden scenarios in {@code scenarios/order-states} pin every pair.
 */
public final class OrderTransitions {

  private static final Map<OrderStatus, Set<OrderStatus>> DELIVERY =
      Map.of(
          PENDING, EnumSet.of(CONFIRMED, PREPARING, READY, OUT_FOR_DELIVERY, CANCELLED),
          CONFIRMED, EnumSet.of(PREPARING, READY, OUT_FOR_DELIVERY, DELIVERED, CANCELLED),
          PREPARING, EnumSet.of(READY, OUT_FOR_DELIVERY, DELIVERED, CANCELLED),
          READY, EnumSet.of(OUT_FOR_DELIVERY, DELIVERED, CANCELLED),
          OUT_FOR_DELIVERY, EnumSet.of(DELIVERED, CANCELLED));

  private static final Map<OrderStatus, Set<OrderStatus>> PICKUP =
      Map.of(
          PENDING, EnumSet.of(CONFIRMED, PREPARING, READY_FOR_PICKUP, PICKED_UP, CANCELLED),
          CONFIRMED, EnumSet.of(PREPARING, READY_FOR_PICKUP, PICKED_UP, CANCELLED),
          PREPARING, EnumSet.of(READY_FOR_PICKUP, PICKED_UP, CANCELLED),
          READY_FOR_PICKUP, EnumSet.of(PICKED_UP, CANCELLED));

  private static final Map<OrderStatus, Set<OrderStatus>> FOR_HERE =
      Map.of(
          PENDING, EnumSet.of(CONFIRMED, PREPARING, READY, SERVED, CANCELLED),
          CONFIRMED, EnumSet.of(PREPARING, READY, SERVED, CANCELLED),
          PREPARING, EnumSet.of(READY, SERVED, CANCELLED),
          READY, EnumSet.of(SERVED, CANCELLED));

  /** The statuses a customer may still cancel from, before the kitchen starts. */
  private static final Set<OrderStatus> CUSTOMER_CANCELLABLE = EnumSet.of(PENDING, CONFIRMED);

  /** What staff can take back: an order that was made ready, sent out or handed over by mistake. */
  private static final Set<OrderStatus> UNDOABLE =
      EnumSet.of(READY, READY_FOR_PICKUP, OUT_FOR_DELIVERY, PICKED_UP, DELIVERED, SERVED);

  /** Holds only static rules, so it is never created. */
  private OrderTransitions() {}

  /**
   * The statuses an order may move to next.
   *
   * @param fulfillment pickup, delivery or for here
   * @param from the current status
   * @return the next statuses; empty for a final status
   */
  public static Set<OrderStatus> next(Fulfillment fulfillment, OrderStatus from) {
    Objects.requireNonNull(fulfillment, "fulfillment");
    Objects.requireNonNull(from, "from");
    Map<OrderStatus, Set<OrderStatus>> table =
        switch (fulfillment) {
          case DELIVERY -> DELIVERY;
          case PICKUP -> PICKUP;
          case FOR_HERE -> FOR_HERE;
        };
    return Set.copyOf(table.getOrDefault(from, Set.of()));
  }

  /**
   * Whether an order may move between two statuses.
   *
   * @param fulfillment pickup, delivery or for here
   * @param from the current status
   * @param to the status asked for
   * @return true when the move is allowed
   */
  public static boolean allowed(Fulfillment fulfillment, OrderStatus from, OrderStatus to) {
    return next(fulfillment, from).contains(Objects.requireNonNull(to, "to"));
  }

  /**
   * Whether an order may go back to the status it had before its last move. One that the kitchen
   * has goes no further back than accepted, and a cancelled one stays so: its money and its coupon
   * went back.
   *
   * @param fulfillment pickup, delivery or for here
   * @param status the current status
   * @param before the status before it
   * @return true when the move can be taken back
   */
  public static boolean undoable(Fulfillment fulfillment, OrderStatus status, OrderStatus before) {
    return UNDOABLE.contains(status) && before != PENDING && allowed(fulfillment, before, status);
  }

  /**
   * Whether a customer may still cancel an order in a status.
   *
   * @param status the current status
   * @return true before the kitchen starts
   */
  public static boolean customerMayCancel(OrderStatus status) {
    return CUSTOMER_CANCELLABLE.contains(status);
  }
}

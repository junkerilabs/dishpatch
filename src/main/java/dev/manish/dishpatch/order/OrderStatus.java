package dev.manish.dishpatch.order;

/**
 * Where an order is in its life. The allowed moves between them are in {@code OrderTransitions} and
 * drawn in docs/architecture/order-states.md.
 */
public enum OrderStatus {
  /** Placed, waiting for the location to accept it (and for an online payment). */
  PENDING,
  /** Accepted by the location. */
  CONFIRMED,
  /** Being made. */
  PREPARING,
  /** A pickup order is ready to collect. */
  READY_FOR_PICKUP,
  /** A delivery order is ready to leave. */
  READY,
  /** A delivery order is on its way. */
  OUT_FOR_DELIVERY,
  /** A pickup order was collected. Final. */
  PICKED_UP,
  /** A delivery order arrived. Final. */
  DELIVERED,
  /** Cancelled. Final. */
  CANCELLED
}

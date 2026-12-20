package dev.manish.dishpatch.order.domain;

/** Where an order is in its life. The allowed moves between them come with KAN-98. */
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

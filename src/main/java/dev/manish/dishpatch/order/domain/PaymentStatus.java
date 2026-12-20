package dev.manish.dishpatch.order.domain;

/** Where the order's payment stands. */
public enum PaymentStatus {
  /** Not paid yet. */
  PENDING,
  /** Paid in full. */
  PAID,
  /** The online payment failed. */
  FAILED,
  /** Part of the payment was refunded. */
  PARTIALLY_REFUNDED,
  /** The whole payment was refunded. */
  REFUNDED
}

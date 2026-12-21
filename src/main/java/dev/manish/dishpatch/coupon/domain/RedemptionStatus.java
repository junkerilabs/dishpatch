package dev.manish.dishpatch.coupon.domain;

/** Where one order's use of a coupon stands (BR-014). */
public enum RedemptionStatus {

  /** Held by an order that waits for its payment. */
  RESERVED,

  /** Kept by a paid order. A partial refund keeps it too. */
  USED,

  /** Given back: the order was cancelled, abandoned before payment or fully refunded. */
  RELEASED
}

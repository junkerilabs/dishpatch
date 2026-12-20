package dev.manish.dishpatch.coupon.domain;

/** How a coupon takes money off an order. */
public enum CouponType {

  /** A share of the eligible subtotal, rounded down to the cent (BR-011). */
  PERCENTAGE,

  /** A fixed amount off. */
  FIXED_AMOUNT,

  /** A fixed amount off once the eligible subtotal reaches a spend. */
  SPEND_X_GET_Y,

  /** One of an item free, at its base price; its modifiers are still charged. */
  FREE_ITEM
}

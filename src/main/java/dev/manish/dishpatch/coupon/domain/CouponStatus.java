package dev.manish.dishpatch.coupon.domain;

/**
 * Whether a coupon can be used at all. Expiry comes from its dates, not from a status: a legacy
 * {@code expired} coupon is imported as {@link #INACTIVE}.
 */
public enum CouponStatus {

  /** Usable within its dates and limits. */
  ACTIVE,

  /** Switched off by the restaurant. */
  INACTIVE
}

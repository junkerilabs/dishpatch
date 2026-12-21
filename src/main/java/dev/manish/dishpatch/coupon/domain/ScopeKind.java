package dev.manish.dishpatch.coupon.domain;

/** What one limit on a coupon names. */
public enum ScopeKind {

  /** A location the coupon is valid at. */
  LOCATION,

  /** A customer the coupon is for. */
  CUSTOMER,

  /** A menu item the discount applies to. */
  ITEM,

  /** A menu category whose items the discount applies to. */
  CATEGORY
}

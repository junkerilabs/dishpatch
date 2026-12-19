package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.error.DomainException;

/** Checks a coupon code against an order and works out its discount. */
public interface CouponChecks {

  /**
   * Checks a code and works out its discount for the current tenant.
   *
   * @param check the code and the order
   * @return the coupon and its discount
   * @throws DomainException with a {@link CouponErrorCode} saying why the order cannot use it
   */
  CouponQuote check(CouponCheck check);
}

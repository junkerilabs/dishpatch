package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.shared.Money;
import java.util.List;

/**
 * How a coupon has been used.
 *
 * @param held uses held by orders that wait for payment
 * @param used uses kept by paid orders
 * @param released uses given back
 * @param discounts the discount kept by paid orders, one total per currency
 */
public record CouponStats(long held, long used, long released, List<Money> discounts) {

  /** Copies the totals. */
  public CouponStats {
    discounts = List.copyOf(discounts);
  }
}

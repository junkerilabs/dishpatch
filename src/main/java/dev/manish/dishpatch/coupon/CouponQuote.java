package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.util.Optional;
import java.util.UUID;

/**
 * A coupon an order may use and what it takes off. The discount goes to the pricing calculator as
 * the order's discount (ADR 0017); it is never more than the subtotal and never zero, because a
 * coupon that takes nothing off is refused instead of spending a use (BR-024).
 *
 * @param couponId the coupon
 * @param version the coupon's version when it was checked, so a use is only held while the coupon
 *     is still the one the check accepted (KAN-280)
 * @param code the code as the coupon stores it, for the order's record
 * @param discount the amount taken off the subtotal, always more than zero (BR-024)
 * @param guestEmail the one guest the code is for (KAN-515), or empty for any other coupon
 */
public record CouponQuote(
    UUID couponId, long version, String code, Money discount, Optional<String> guestEmail) {

  /**
   * A coupon that isn't for one guest.
   *
   * @param couponId the coupon
   * @param version the coupon's version when it was checked
   * @param code the code as the coupon stores it
   * @param discount the amount taken off the subtotal
   */
  public CouponQuote(UUID couponId, long version, String code, Money discount) {
    this(couponId, version, code, discount, Optional.empty());
  }
}

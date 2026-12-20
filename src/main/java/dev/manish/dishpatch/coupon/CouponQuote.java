package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * A coupon an order may use and what it takes off. The discount goes to the pricing calculator as
 * the order's discount (ADR 0017); it is never more than the subtotal and may be zero, such as a
 * spend x get y coupon before the spend is reached.
 *
 * @param couponId the coupon
 * @param code the code as the coupon stores it, for the order's record
 * @param discount the amount taken off the subtotal
 */
public record CouponQuote(UUID couponId, String code, Money discount) {}

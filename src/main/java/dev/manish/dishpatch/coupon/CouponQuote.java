package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * A coupon an order may use and what it takes off. The discount goes to the pricing calculator as
 * the order's discount (ADR 0017); it is never more than the subtotal and never zero, because a
 * coupon that takes nothing off is refused instead of spending a use (BR-024).
 *
 * @param couponId the coupon
 * @param code the code as the coupon stores it, for the order's record
 * @param discount the amount taken off the subtotal, always more than zero (BR-024)
 */
public record CouponQuote(UUID couponId, String code, Money discount) {}

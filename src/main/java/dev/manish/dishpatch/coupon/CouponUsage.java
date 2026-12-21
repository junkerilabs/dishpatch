package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Optional;
import java.util.UUID;

/**
 * Holds, keeps and gives back coupon uses in the ordering transaction (KAN-103). The database
 * enforces the limits, so concurrent checkouts never take more uses than a coupon allows.
 */
public interface CouponUsage {

  /**
   * Holds one use of a coupon for a new order. Call it in the transaction that saves the order,
   * after {@link CouponChecks#check}, so a refusal rolls the order back too.
   *
   * @param couponId the coupon the check accepted
   * @param orderId the new order
   * @param customerId the signed-in customer, or empty for a guest
   * @param discount what the order gets off, from the check
   * @throws DomainException with {@link CouponErrorCode#COUPON_NOT_VALID} when the last use was
   *     taken meanwhile, or {@link CouponErrorCode#COUPON_ALREADY_USED} or {@link
   *     CouponErrorCode#COUPON_CUSTOMER_LIMIT} when the customer's own limit was reached meanwhile
   */
  void reserve(UUID couponId, UUID orderId, Optional<UUID> customerId, Money discount);

  /**
   * Keeps an order's coupon use for good once the order is paid. Nothing happens for an order that
   * used no coupon or whose use was given back.
   *
   * @param orderId the order
   */
  void markUsed(UUID orderId);

  /**
   * Gives an order's coupon use back, when the order is cancelled, abandoned before payment or
   * fully refunded (BR-014). A partial refund keeps the use, so it does not call this. Nothing
   * happens for an order that used no coupon or whose use was already given back.
   *
   * @param orderId the order
   */
  void release(UUID orderId);
}

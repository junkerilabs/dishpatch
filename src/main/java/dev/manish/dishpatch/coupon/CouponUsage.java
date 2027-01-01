package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Holds, keeps and gives back coupon uses in the ordering transaction (KAN-103). The database
 * enforces the limits, so concurrent checkouts never take more uses than a coupon allows.
 */
public interface CouponUsage {

  /**
   * Holds one use of a coupon for a new order. Call it in the transaction that saves the order,
   * after {@link CouponChecks#check}, so a refusal rolls the order back too. An order that gave its
   * use back may hold another.
   *
   * @param quote what the check accepted: the coupon as it was then, and what the order gets off
   * @param orderId the new order
   * @param customerId the signed-in customer, or empty for a guest
   * @throws DomainException with {@link CouponErrorCode#COUPON_NOT_VALID} when the last use was
   *     taken or the coupon was changed or archived meanwhile, {@link
   *     CouponErrorCode#COUPON_ALREADY_USED} or {@link CouponErrorCode#COUPON_CUSTOMER_LIMIT} when
   *     the customer's own limit was reached meanwhile, or {@link
   *     CouponErrorCode#COUPON_FIRST_ORDER_ONLY} when the customer's first order used it meanwhile
   */
  void reserve(CouponQuote quote, UUID orderId, Optional<UUID> customerId);

  /**
   * What an order's coupon takes off once the order's dishes are others (KAN-499). The coupon still
   * has to fit them, such as its minimum and the dishes it is for; whether it may still be used was
   * settled when the order got it. Nothing is given back here: {@link #release} does that.
   *
   * @param orderId the order
   * @param lines its lines now; at least one
   * @return the discount, now also kept with the use, or empty when the order holds no coupon or
   *     its coupon no longer fits
   */
  Optional<Money> reprice(UUID orderId, List<CouponLine> lines);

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

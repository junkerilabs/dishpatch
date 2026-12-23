package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What a coupon gives and when it can be used. Amounts are in the currency of the order the coupon
 * is used on, with at most two decimal places.
 *
 * @param type how the coupon takes money off
 * @param percentOff for {@link CouponType#PERCENTAGE}: the share off, more than 0 and at most 100
 * @param amountOff for {@link CouponType#FIXED_AMOUNT} and {@link CouponType#SPEND_X_GET_Y}: the
 *     amount off
 * @param minimumSpend for {@link CouponType#SPEND_X_GET_Y}: the eligible subtotal that earns it
 * @param freeItemId for {@link CouponType#FREE_ITEM}: the item given free
 * @param maximumDiscount the most any order gets off, or null for no cap; caps every type
 * @param minimumOrder the subtotal an order needs to use the coupon, or null for none
 * @param validFrom when the coupon starts, inclusive
 * @param validUntil when it ends, inclusive, or null for never
 * @param maxUses how many orders may use it in all, or null for no limit
 * @param maxUsesPerCustomer how many times one customer may use it, or null for no limit; 1 makes a
 *     one-time coupon
 * @param firstOrderOnly whether only a customer's first order may use it
 */
public record CouponTerms(
    CouponType type,
    BigDecimal percentOff,
    BigDecimal amountOff,
    BigDecimal minimumSpend,
    UUID freeItemId,
    BigDecimal maximumDiscount,
    BigDecimal minimumOrder,
    Instant validFrom,
    Instant validUntil,
    Integer maxUses,
    Integer maxUsesPerCustomer,
    boolean firstOrderOnly) {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /**
   * Checks that the terms fit the type and the amounts and limits make sense.
   *
   * @throws DomainException with {@link CouponErrorCode#COUPON_TERMS_INVALID} if they do not
   */
  public CouponTerms {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(validFrom, "validFrom");
    boolean fits =
        switch (type) {
          case PERCENTAGE ->
              percentOff != null && amountOff == null && minimumSpend == null && freeItemId == null;
          case FIXED_AMOUNT ->
              amountOff != null && percentOff == null && minimumSpend == null && freeItemId == null;
          case SPEND_X_GET_Y ->
              amountOff != null && minimumSpend != null && percentOff == null && freeItemId == null;
          case FREE_ITEM ->
              freeItemId != null && percentOff == null && amountOff == null && minimumSpend == null;
        };
    if (!fits) {
      throw invalid("The terms do not fit a %s coupon".formatted(type));
    }
    if (percentOff != null && (percentOff.signum() <= 0 || percentOff.compareTo(HUNDRED) > 0)) {
      throw invalid("The percentage off must be more than 0 and at most 100");
    }
    // A coupon that takes nothing off is refused when it is saved (KAN-264), not left to fail
    // every order it is used on: 0% above, a $0 amount off, and a $0 maximum discount, which
    // caps every order's discount to nothing.
    if (amountOff != null && amountOff.signum() <= 0) {
      throw invalid("The amount off must be more than zero");
    }
    if (maximumDiscount != null && maximumDiscount.signum() <= 0) {
      throw invalid("The maximum discount must be more than zero, or no cap at all");
    }
    for (BigDecimal amount : new BigDecimal[] {minimumSpend, minimumOrder}) {
      if (amount != null && amount.signum() < 0) {
        throw invalid("Coupon amounts cannot be negative");
      }
    }
    if (validUntil != null && !validUntil.isAfter(validFrom)) {
      throw invalid("A coupon must end after it starts");
    }
    if ((maxUses != null && maxUses < 1)
        || (maxUsesPerCustomer != null && maxUsesPerCustomer < 1)) {
      throw invalid("Use limits must be at least 1");
    }
  }

  private static DomainException invalid(String detail) {
    return new DomainException(CouponErrorCode.COUPON_TERMS_INVALID, "%s.".formatted(detail));
  }

  /**
   * Whether the coupon depends on who the customer is, so a guest has to sign in to use it.
   *
   * @return true for a per-customer limit or a first-order coupon
   */
  public boolean needsCustomer() {
    return maxUsesPerCustomer != null || firstOrderOnly;
  }
}

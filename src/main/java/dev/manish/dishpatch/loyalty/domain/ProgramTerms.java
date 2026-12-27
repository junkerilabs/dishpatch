package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.shared.Money;
import jakarta.persistence.Embeddable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;

/**
 * The program's rules for earning, paying with points, tiers and expiry, as stored in its settings,
 * and the calculations that need nothing else. Pure; stored as part of {@link LoyaltySettings}.
 *
 * <p>Rounding: points are whole numbers and are always rounded down, so a member never gets a
 * fraction of a point; money worked out from points is rounded down to the currency's smallest
 * unit, so points never pay more than their stated value.
 *
 * @param pointsPerDollar points for each whole currency unit paid, 0 to 1000 with up to two decimal
 *     places, before any tier
 * @param pointsDiscountEnabled whether members may pay with points
 * @param redeemPoints the size of one pay-with-points block, at least 1
 * @param redeemValue what one block takes off, more than zero, with up to two decimal places
 * @param minRedeemPoints the fewest points one redemption may use, at least one block
 * @param maxRedeemPercent the largest share of the subtotal after the coupon that points may pay, 1
 *     to 100
 * @param tiersEnabled whether tiers apply
 * @param tierWindowMonths the months of earning that count toward a tier, 0 for all time
 * @param expiryEnabled whether points expire
 * @param expiryMonths the months without activity after which the whole balance expires, 1 to 120
 */
@Embeddable
public record ProgramTerms(
    BigDecimal pointsPerDollar,
    boolean pointsDiscountEnabled,
    int redeemPoints,
    BigDecimal redeemValue,
    int minRedeemPoints,
    int maxRedeemPercent,
    boolean tiersEnabled,
    int tierWindowMonths,
    boolean expiryEnabled,
    int expiryMonths) {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
  private static final BigDecimal MAX_POINTS_PER_DOLLAR = BigDecimal.valueOf(1000);
  private static final int MAX_MONTHS = 120;

  // Declared after the limits above, which the constructor reads while the class initializes.
  /** The terms a new program starts with, the same as the database defaults (V400). */
  public static final ProgramTerms DEFAULTS =
      new ProgramTerms(
          BigDecimal.ONE, true, 100, new BigDecimal("5.00"), 100, 50, false, 12, false, 12);

  /**
   * Checks the terms against the same limits as the database.
   *
   * @throws IllegalArgumentException if a value is out of range
   */
  public ProgramTerms {
    pointsPerDollar = twoPlaces(Objects.requireNonNull(pointsPerDollar, "pointsPerDollar"));
    redeemValue = twoPlaces(Objects.requireNonNull(redeemValue, "redeemValue"));
    if (pointsPerDollar.signum() < 0 || pointsPerDollar.compareTo(MAX_POINTS_PER_DOLLAR) > 0) {
      throw new IllegalArgumentException("Points per dollar must be 0 to 1000");
    }
    if (redeemPoints < 1 || redeemValue.signum() <= 0 || minRedeemPoints < redeemPoints) {
      throw new IllegalArgumentException(
          "A block needs a point and a value, and the minimum at least one block");
    }
    if (maxRedeemPercent < 1 || maxRedeemPercent > 100) {
      throw new IllegalArgumentException("The largest share points may pay must be 1 to 100");
    }
    if (tierWindowMonths < 0
        || tierWindowMonths > MAX_MONTHS
        || expiryMonths < 1
        || expiryMonths > MAX_MONTHS) {
      throw new IllegalArgumentException(
          "The tier window must be 0 to %d months and expiry 1 to %d"
              .formatted(MAX_MONTHS, MAX_MONTHS));
    }
  }

  /**
   * The points of a balance that a member may pay with, before any order limits them: whole blocks
   * only, and zero while that is under the minimum or paying with points is off.
   *
   * @param balance the member's balance
   * @return the points, a whole number of blocks, or zero
   */
  public int usable(int balance) {
    return pointsDiscountEnabled && balance > 0 ? inBlocks(balance / redeemPoints) : 0;
  }

  /**
   * The most points a member may pay with on an order: whole blocks, no more than the largest share
   * of the subtotal after the coupon and no more than the balance; zero when that is under the
   * minimum or paying with points is off.
   *
   * @param subtotalAfterCoupon the order's subtotal less the coupon
   * @param balance the member's balance
   * @return the points, a whole number of blocks, or zero
   */
  public int maxRedeemable(Money subtotalAfterCoupon, int balance) {
    int usable = usable(balance);
    if (usable == 0) {
      return 0;
    }
    long blocksByShare =
        subtotalAfterCoupon
            .amount()
            .multiply(BigDecimal.valueOf(maxRedeemPercent))
            .divide(redeemValue.multiply(HUNDRED), 0, RoundingMode.FLOOR)
            .longValueExact();
    return inBlocks(Math.min(blocksByShare, usable / redeemPoints));
  }

  /** The points of that many blocks, or zero when they are under the minimum. */
  private int inBlocks(long blocks) {
    long points = blocks * redeemPoints;
    return points < minRedeemPoints ? 0 : Math.toIntExact(points);
  }

  /**
   * Finds the first reason a member may not pay with these points, checked in the order of {@link
   * LoyaltyErrorCode}.
   *
   * @param points the points the member chose
   * @param subtotalAfterCoupon the order's subtotal less the coupon
   * @param balance the member's balance
   * @return the reason, or empty when the points may be used
   */
  public Optional<LoyaltyErrorCode> redemptionRefusal(
      int points, Money subtotalAfterCoupon, int balance) {
    LoyaltyErrorCode refusal = null;
    if (!pointsDiscountEnabled) {
      refusal = LoyaltyErrorCode.LOYALTY_POINTS_DISABLED;
    } else if (points <= 0) {
      refusal = LoyaltyErrorCode.LOYALTY_POINTS_NOT_POSITIVE;
    } else if (points % redeemPoints != 0) {
      refusal = LoyaltyErrorCode.LOYALTY_POINTS_NOT_IN_BLOCKS;
    } else if (points < minRedeemPoints) {
      refusal = LoyaltyErrorCode.LOYALTY_POINTS_BELOW_MINIMUM;
    } else if (points > balance) {
      refusal = LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS;
    } else if (points > maxRedeemable(subtotalAfterCoupon, balance)) {
      refusal = LoyaltyErrorCode.LOYALTY_POINTS_OVER_LIMIT;
    }
    return Optional.ofNullable(refusal);
  }

  /**
   * What points take off an order: their share of the block value, rounded down to the currency's
   * smallest unit.
   *
   * @param points the points, zero or more
   * @param currency the order's currency
   * @return the amount
   */
  public Money valueOf(int points, Currency currency) {
    return new Money(valueOf(points, currency.getDefaultFractionDigits()), currency);
  }

  /**
   * What points are worth at the block value, rounded down to the given scale; for reports that
   * span every location, so have no one currency.
   *
   * @param points the points, zero or more
   * @param scale the decimal places to keep
   * @return the amount
   */
  public BigDecimal valueOf(long points, int scale) {
    return BigDecimal.valueOf(points)
        .multiply(redeemValue)
        .divide(BigDecimal.valueOf(redeemPoints), scale, RoundingMode.DOWN);
  }

  /**
   * When a member's whole balance expires: the expiry period after their last activity, counted in
   * calendar months in UTC.
   *
   * @param lastActivity the last activity, or when the member joined if they had none
   * @return the time, or empty when points do not expire
   */
  public Optional<Instant> expiresAt(Instant lastActivity) {
    if (!expiryEnabled) {
      return Optional.empty();
    }
    return Optional.of(lastActivity.atOffset(ZoneOffset.UTC).plusMonths(expiryMonths).toInstant());
  }

  /**
   * The start of the window whose qualifying points decide the tier, counted in calendar months in
   * UTC.
   *
   * @param now the time of the check
   * @return the start, or empty when every month counts
   */
  public Optional<Instant> qualifyingSince(Instant now) {
    if (tierWindowMonths == 0) {
      return Optional.empty();
    }
    return Optional.of(now.atOffset(ZoneOffset.UTC).minusMonths(tierWindowMonths).toInstant());
  }

  /**
   * Sets a stored decimal to the two places its column holds, so terms read back from the database
   * equal the same terms built in code.
   *
   * @throws IllegalArgumentException if the value has more than two decimal places
   */
  private static BigDecimal twoPlaces(BigDecimal value) {
    if (value.stripTrailingZeros().scale() > 2) {
      throw new IllegalArgumentException(
          "%s has more than two decimal places".formatted(value.toPlainString()));
    }
    return value.setScale(2, RoundingMode.UNNECESSARY);
  }
}

package dev.manish.dishpatch.pricing;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * What staff ask to take off an order (KAN-376). {@link OrderPricing#staffDiscount} works out what
 * it comes to.
 *
 * @param unit whether {@code value} is a share or an amount
 * @param value the percent, above 0 and at most 100, or the amount, above 0
 */
public record StaffDiscount(Unit unit, BigDecimal value) {

  private static final BigDecimal ALL = BigDecimal.valueOf(100);

  /**
   * Checks the value.
   *
   * @throws IllegalArgumentException if the value is not above zero, or a percent is above 100
   */
  public StaffDiscount {
    Objects.requireNonNull(unit, "unit");
    if (value.signum() <= 0 || (unit == Unit.PERCENT && value.compareTo(ALL) > 0)) {
      throw new IllegalArgumentException("A staff discount is above 0, and a percent at most 100");
    }
  }

  /** What a staff discount's value counts. */
  public enum Unit {
    /** A share of the food and drink. */
    PERCENT,
    /** Money, in the order's currency. */
    AMOUNT
  }
}

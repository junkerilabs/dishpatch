package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * A service charge that the restaurant adds to an order, such as a tip for a large group (KAN-492).
 *
 * @param percent the share of the food and drink after discounts, above 0 and at most 100
 * @param taxed whether it is taxed like the food, which some states require
 */
public record ServiceCharge(BigDecimal percent, boolean taxed) {

  private static final BigDecimal ALL = BigDecimal.valueOf(100);

  /**
   * Checks the percent.
   *
   * @throws IllegalArgumentException if it is not above 0 and at most 100
   */
  public ServiceCharge {
    Objects.requireNonNull(percent, "percent");
    if (percent.signum() <= 0 || percent.compareTo(ALL) > 0) {
      throw new IllegalArgumentException(
          "A service charge is above 0 and at most 100 percent, was " + percent.toPlainString());
    }
  }

  /**
   * What it comes to, rounded half up to the cent.
   *
   * @param food the food and drink less any discount
   * @return the amount
   */
  public Money on(Money food) {
    return new Money(
        food.amount()
            .multiply(percent)
            .divide(ALL, food.currency().getDefaultFractionDigits(), RoundingMode.HALF_UP),
        food.currency());
  }
}

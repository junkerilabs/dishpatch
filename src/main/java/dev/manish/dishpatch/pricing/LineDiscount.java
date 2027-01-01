package dev.manish.dishpatch.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What staff take off one dish of an order (KAN-490): a percent, an amount, all of it, or down to a
 * price they type.
 *
 * @param kind which of them
 * @param value the percent, above 0 and at most 100; the amount off the line or the price of one,
 *     above 0; or {@code null} for a free dish
 * @param units how many of the dish it is for. More of them added later cost what they always did,
 *     so nobody gives ten dishes away with the discount of one
 */
public record LineDiscount(Kind kind, @Nullable BigDecimal value, int units) {

  private static final BigDecimal ALL = BigDecimal.valueOf(100);

  /**
   * Checks the value.
   *
   * @throws IllegalArgumentException if the value does not go with the kind, or it is for no dish
   */
  public LineDiscount {
    Objects.requireNonNull(kind, "kind");
    if (units < 1) {
      throw new IllegalArgumentException("A line discount is for at least one dish, was " + units);
    }
    if ((kind == Kind.FREE) != (value == null)
        || (value != null && value.signum() <= 0)
        || (kind == Kind.PERCENT && value.compareTo(ALL) > 0)) {
      throw new IllegalArgumentException("No line discount is %s %s".formatted(kind, value));
    }
  }

  /**
   * What it takes off: a percent is rounded down to the cent like every other discount's (BR-011),
   * and nothing takes more than the line costs.
   *
   * @param unitPrice the price of one with its choices
   * @param quantity how many the line has now
   * @return the amount off the line, before tax
   */
  public BigDecimal off(BigDecimal unitPrice, int quantity) {
    BigDecimal discounted = BigDecimal.valueOf(Math.min(units, quantity));
    return switch (kind) {
      case FREE -> unitPrice.multiply(discounted);
      case PERCENT ->
          unitPrice
              .multiply(discounted)
              .multiply(Objects.requireNonNull(value))
              .divide(ALL, unitPrice.scale(), RoundingMode.DOWN);
      case AMOUNT ->
          Objects.requireNonNull(value).min(unitPrice.multiply(BigDecimal.valueOf(quantity)));
      case PRICE ->
          unitPrice
              .subtract(Objects.requireNonNull(value))
              .max(BigDecimal.ZERO)
              .multiply(discounted);
    };
  }

  /** How staff make a dish cheaper. */
  public enum Kind {
    /** A share of the dish's price. */
    PERCENT,
    /** Money off the line, however many of the dish it has. */
    AMOUNT,
    /** Another, lower price for one of them. */
    PRICE,
    /** Nothing to pay for it. */
    FREE
  }
}

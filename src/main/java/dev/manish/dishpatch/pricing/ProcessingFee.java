package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * What the card processor charges on a payment: a percentage of the amount plus a fixed fee
 * (KAN-216). It is configuration with effective dates, never a number in the code.
 *
 * @param rate the percentage as a fraction from 0 up to but not including 1 ({@code 0.029} is 2.9
 *     percent)
 * @param fixedFee the fixed fee charged on every payment
 */
public record ProcessingFee(BigDecimal rate, Money fixedFee) {

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if the rate is outside 0 to 1 or the fixed fee is negative
   */
  public ProcessingFee {
    Objects.requireNonNull(rate, "rate");
    Objects.requireNonNull(fixedFee, "fixedFee");
    if (rate.signum() < 0 || rate.compareTo(BigDecimal.ONE) >= 0) {
      throw new IllegalArgumentException(
          "A processing rate must be from 0 up to 1, was %s".formatted(rate.toPlainString()));
    }
    if (fixedFee.isNegative()) {
      throw new IllegalArgumentException("A processing fixed fee cannot be negative");
    }
  }
}

package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * What a location adds to every order: its tax rate, restaurant fee and in-house delivery terms.
 *
 * @param taxRate the tax rate as a fraction, from 0 to 1 ({@code 0.08} is 8 percent)
 * @param restaurantFee the restaurant fee charged on every order
 * @param deliveryOffered whether the location delivers
 * @param deliveryFee the flat fee for a delivery order
 */
public record LocationCharges(
    BigDecimal taxRate, Money restaurantFee, boolean deliveryOffered, Money deliveryFee) {

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if the tax rate is outside 0 to 1, a fee is negative or the
   *     fees are in different currencies
   */
  public LocationCharges {
    Objects.requireNonNull(taxRate, "taxRate");
    Objects.requireNonNull(restaurantFee, "restaurantFee");
    Objects.requireNonNull(deliveryFee, "deliveryFee");
    if (taxRate.signum() < 0 || taxRate.compareTo(BigDecimal.ONE) > 0) {
      throw new IllegalArgumentException(
          "Tax rate must be from 0 to 1, was " + taxRate.toPlainString());
    }
    if (restaurantFee.isNegative() || deliveryFee.isNegative()) {
      throw new IllegalArgumentException("Fees cannot be negative");
    }
    if (!restaurantFee.currency().equals(deliveryFee.currency())) {
      throw new IllegalArgumentException("Fees must be in one currency");
    }
  }
}

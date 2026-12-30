package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;

/**
 * The money parts of an order, each already rounded to the cent. Orders and refunds store these
 * parts; the total is always worked out from them, so the stored parts add up to the stored total
 * and to the card charge (BR-013).
 *
 * @param subtotal the sum of the line totals
 * @param discount what the store coupon, the loyalty reward or points and staff took off
 * @param tax the tax on the subtotal less the discount (BR-017)
 * @param restaurantFee the location's restaurant fee
 * @param deliveryFee the delivery fee, zero for pickup
 * @param tip the tip
 */
public record PriceBreakdown(
    Money subtotal, Money discount, Money tax, Money restaurantFee, Money deliveryFee, Money tip) {

  /** Checks that every part is present. */
  public PriceBreakdown {
    Objects.requireNonNull(subtotal, "subtotal");
    Objects.requireNonNull(discount, "discount");
    Objects.requireNonNull(tax, "tax");
    Objects.requireNonNull(restaurantFee, "restaurantFee");
    Objects.requireNonNull(deliveryFee, "deliveryFee");
    Objects.requireNonNull(tip, "tip");
  }

  /**
   * The amount the customer pays: subtotal plus tax, restaurant fee, delivery fee and tip, less the
   * discount.
   *
   * @return the total
   */
  public Money total() {
    return subtotal.minus(discount).plus(tax).plus(restaurantFee).plus(deliveryFee).plus(tip);
  }
}

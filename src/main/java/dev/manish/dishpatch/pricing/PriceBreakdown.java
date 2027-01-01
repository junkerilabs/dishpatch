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
 * @param serviceCharge the service charge for the table, before tax; zero for none (KAN-492)
 */
public record PriceBreakdown(
    Money subtotal,
    Money discount,
    Money tax,
    Money restaurantFee,
    Money deliveryFee,
    Money tip,
    Money serviceCharge) {

  /** Checks that every part is present. */
  public PriceBreakdown {
    Objects.requireNonNull(subtotal, "subtotal");
    Objects.requireNonNull(discount, "discount");
    Objects.requireNonNull(tax, "tax");
    Objects.requireNonNull(restaurantFee, "restaurantFee");
    Objects.requireNonNull(deliveryFee, "deliveryFee");
    Objects.requireNonNull(tip, "tip");
    Objects.requireNonNull(serviceCharge, "serviceCharge");
  }

  /**
   * An order without a service charge, as all but those at tables are.
   *
   * @param subtotal as above
   * @param discount as above
   * @param tax as above
   * @param restaurantFee as above
   * @param deliveryFee as above
   * @param tip as above
   */
  public PriceBreakdown(
      Money subtotal,
      Money discount,
      Money tax,
      Money restaurantFee,
      Money deliveryFee,
      Money tip) {
    this(subtotal, discount, tax, restaurantFee, deliveryFee, tip, Money.zero(subtotal.currency()));
  }

  /**
   * The amount the customer pays: subtotal plus tax, restaurant fee, service charge, delivery fee
   * and tip, less the discount.
   *
   * @return the total
   */
  public Money total() {
    return subtotal
        .minus(discount)
        .plus(tax)
        .plus(restaurantFee)
        .plus(serviceCharge)
        .plus(deliveryFee)
        .plus(tip);
  }
}

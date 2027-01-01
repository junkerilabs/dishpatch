package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Objects;

/**
 * Everything the calculator needs to price an order.
 *
 * @param lines the order's lines, at least one
 * @param fulfillment pickup, delivery or for here
 * @param charges the location's tax rate and fees
 * @param discount what the store coupon, the loyalty reward or points and staff take off the whole
 *     order, worked out before; zero for none. What comes off one line is with that line
 * @param tip the tip, already checked with {@link OrderPricing#tip}; zero for none
 */
public record PricingRequest(
    List<PriceLine> lines,
    Fulfillment fulfillment,
    LocationCharges charges,
    Money discount,
    Money tip) {

  /**
   * Checks the parts and copies the lines.
   *
   * @throws IllegalArgumentException if there are no lines or the discount or tip is negative
   */
  public PricingRequest {
    lines = List.copyOf(lines);
    Objects.requireNonNull(fulfillment, "fulfillment");
    Objects.requireNonNull(charges, "charges");
    Objects.requireNonNull(discount, "discount");
    Objects.requireNonNull(tip, "tip");
    if (lines.isEmpty()) {
      throw new IllegalArgumentException("An order needs at least one line");
    }
    if (discount.isNegative() || tip.isNegative()) {
      throw new IllegalArgumentException("The discount and tip cannot be negative");
    }
  }
}

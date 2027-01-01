package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Everything the calculator needs to price an order.
 *
 * @param lines the order's lines, at least one
 * @param fulfillment pickup, delivery or for here
 * @param charges the location's tax rate and fees
 * @param discount what the store coupon, the loyalty reward or points and staff take off the whole
 *     order, worked out before; zero for none. What comes off one line is with that line
 * @param tip the tip, already checked with {@link OrderPricing#tip}; zero for none
 * @param serviceCharge the service charge for the table; empty for none (KAN-492)
 */
public record PricingRequest(
    List<PriceLine> lines,
    Fulfillment fulfillment,
    LocationCharges charges,
    Money discount,
    Money tip,
    Optional<ServiceCharge> serviceCharge) {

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
    Objects.requireNonNull(serviceCharge, "serviceCharge");
    if (lines.isEmpty()) {
      throw new IllegalArgumentException("An order needs at least one line");
    }
    if (discount.isNegative() || tip.isNegative()) {
      throw new IllegalArgumentException("The discount and tip cannot be negative");
    }
  }

  /**
   * An order without a service charge.
   *
   * @param lines as above
   * @param fulfillment as above
   * @param charges as above
   * @param discount as above
   * @param tip as above
   */
  public PricingRequest(
      List<PriceLine> lines,
      Fulfillment fulfillment,
      LocationCharges charges,
      Money discount,
      Money tip) {
    this(lines, fulfillment, charges, discount, tip, Optional.empty());
  }
}

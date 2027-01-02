package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An order a coupon code is checked against, the same at quote time and at order time.
 *
 * @param code the code as the customer typed it; case and surrounding spaces do not matter
 * @param locationId the location the order is for
 * @param customerId the signed-in customer, or empty for a guest
 * @param firstOrder whether this is the customer's first order; the ordering module knows
 * @param lines the order's lines, at least one, all in one currency
 * @param email the address the order is for, which a code for one guest goes by (KAN-515); empty
 *     while nobody said it
 */
public record CouponCheck(
    String code,
    UUID locationId,
    Optional<UUID> customerId,
    boolean firstOrder,
    List<CouponLine> lines,
    Optional<String> email) {

  /**
   * Checks the parts and copies the lines.
   *
   * @throws IllegalArgumentException if there are no lines or they are in different currencies
   */
  public CouponCheck {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(customerId, "customerId");
    Objects.requireNonNull(email, "email");
    lines = List.copyOf(lines);
    if (lines.isEmpty()) {
      throw new IllegalArgumentException("An order needs at least one line");
    }
    if (lines.stream().map(line -> line.lineTotal().currency()).distinct().count() > 1) {
      throw new IllegalArgumentException("An order's lines must be in one currency");
    }
  }

  /**
   * An order that says no address yet.
   *
   * @param code the code as the customer typed it
   * @param locationId the location the order is for
   * @param customerId the signed-in customer, or empty for a guest
   * @param firstOrder whether this is the customer's first order
   * @param lines the order's lines
   */
  public CouponCheck(
      String code,
      UUID locationId,
      Optional<UUID> customerId,
      boolean firstOrder,
      List<CouponLine> lines) {
    this(code, locationId, customerId, firstOrder, lines, Optional.empty());
  }

  /**
   * The order's subtotal before any discount.
   *
   * @return the sum of the line totals
   */
  public Money subtotal() {
    Money subtotal = Money.zero(lines.getFirst().lineTotal().currency());
    for (CouponLine line : lines) {
      subtotal = subtotal.plus(line.lineTotal());
    }
    return subtotal;
  }
}

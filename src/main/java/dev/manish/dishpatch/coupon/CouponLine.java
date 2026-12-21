package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;
import java.util.UUID;

/**
 * One line of the order a coupon is checked against.
 *
 * @param itemId the menu item
 * @param categoryId the item's category
 * @param basePrice one of the item at its own price, without modifiers
 * @param lineTotal the line's total with modifiers and quantity
 */
public record CouponLine(UUID itemId, UUID categoryId, Money basePrice, Money lineTotal) {

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if the prices are in different currencies or negative
   */
  public CouponLine {
    Objects.requireNonNull(itemId, "itemId");
    Objects.requireNonNull(categoryId, "categoryId");
    Objects.requireNonNull(basePrice, "basePrice");
    Objects.requireNonNull(lineTotal, "lineTotal");
    if (!basePrice.currency().equals(lineTotal.currency())) {
      throw new IllegalArgumentException("A line's prices must be in one currency");
    }
    if (basePrice.isNegative() || lineTotal.isNegative()) {
      throw new IllegalArgumentException("A line's prices cannot be negative");
    }
  }
}

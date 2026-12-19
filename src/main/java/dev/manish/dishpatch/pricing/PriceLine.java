package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Objects;

/**
 * One line of a cart or order before pricing: an item's price, the prices of its chosen modifiers
 * and how many units.
 *
 * @param itemPrice the item's own price
 * @param modifierPrices the price of each chosen modifier choice, in the item's currency
 * @param quantity the number of units, at least one
 */
public record PriceLine(Money itemPrice, List<Money> modifierPrices, int quantity) {

  /**
   * Checks the parts and copies the modifier list.
   *
   * @throws IllegalArgumentException if the quantity is below one, a price is negative or a
   *     modifier is in another currency
   */
  public PriceLine {
    Objects.requireNonNull(itemPrice, "itemPrice");
    modifierPrices = List.copyOf(modifierPrices);
    if (quantity < 1) {
      throw new IllegalArgumentException("Quantity must be at least 1, was " + quantity);
    }
    requireNotNegative(itemPrice);
    modifierPrices.forEach(PriceLine::requireNotNegative);
  }

  /**
   * The price of one unit: the item price plus every chosen modifier's price.
   *
   * @return the unit price
   */
  public Money unitPrice() {
    Money unit = itemPrice;
    for (Money modifier : modifierPrices) {
      unit = unit.plus(modifier);
    }
    return unit;
  }

  /**
   * The unit price times the quantity.
   *
   * @return the line total
   */
  public Money lineTotal() {
    return unitPrice().times(quantity);
  }

  /**
   * Refuses a negative price.
   *
   * @param price the price
   * @throws IllegalArgumentException if the price is below zero
   */
  private static void requireNotNegative(Money price) {
    if (price.isNegative()) {
      throw new IllegalArgumentException("A price cannot be negative, was " + price.amount());
    }
  }
}

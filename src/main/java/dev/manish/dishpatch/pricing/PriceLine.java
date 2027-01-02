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
 * @param off what came off this line alone, by staff (KAN-490) or by itself (KAN-519), at most what
 *     it costs; zero for none
 */
public record PriceLine(Money itemPrice, List<Money> modifierPrices, int quantity, Money off) {

  /**
   * Checks the parts and copies the modifier list.
   *
   * @throws IllegalArgumentException if the quantity is below one, a price is negative, a modifier
   *     is in another currency or more comes off than the line costs
   */
  public PriceLine {
    Objects.requireNonNull(itemPrice, "itemPrice");
    modifierPrices = List.copyOf(modifierPrices);
    if (quantity < 1) {
      throw new IllegalArgumentException("Quantity must be at least 1, was " + quantity);
    }
    requireNotNegative(itemPrice);
    modifierPrices.forEach(PriceLine::requireNotNegative);
    requireNotNegative(off);
    Money whole = itemPrice;
    for (Money modifier : modifierPrices) {
      whole = whole.plus(modifier);
    }
    if (off.isGreaterThan(whole.times(quantity))) {
      throw new IllegalArgumentException("A line can't cost less than nothing");
    }
  }

  /**
   * A line that nothing comes off by itself.
   *
   * @param itemPrice the item's own price
   * @param modifierPrices the price of each chosen modifier choice, in the item's currency
   * @param quantity the number of units, at least one
   */
  public PriceLine(Money itemPrice, List<Money> modifierPrices, int quantity) {
    this(itemPrice, modifierPrices, quantity, Money.zero(itemPrice.currency()));
  }

  /**
   * This line with something off it.
   *
   * @param amount what comes off the line alone, in place of what did
   * @return the line
   */
  public PriceLine withOff(Money amount) {
    return new PriceLine(itemPrice, modifierPrices, quantity, amount);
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

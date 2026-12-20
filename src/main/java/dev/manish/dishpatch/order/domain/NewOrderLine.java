package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.PricedLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One line of an order being placed, with the menu details to snapshot and its priced amounts.
 *
 * @param menuItemId the menu item
 * @param itemName the item's name as the customer saw it
 * @param itemPrice the item's price, before modifiers
 * @param modifiers the chosen modifier choices
 * @param specialInstructions the customer's note for the kitchen, saved as typed (BR-012); empty
 *     for none
 * @param priced the line as the pricing calculator priced it
 */
public record NewOrderLine(
    UUID menuItemId,
    String itemName,
    BigDecimal itemPrice,
    List<Modifier> modifiers,
    String specialInstructions,
    PricedLine priced) {

  /** Checks the parts and copies the modifiers. */
  public NewOrderLine {
    Objects.requireNonNull(menuItemId, "menuItemId");
    Objects.requireNonNull(itemName, "itemName");
    Objects.requireNonNull(itemPrice, "itemPrice");
    modifiers = List.copyOf(modifiers);
    Objects.requireNonNull(specialInstructions, "specialInstructions");
    Objects.requireNonNull(priced, "priced");
  }

  /**
   * A chosen modifier, with its names and price as the customer saw them.
   *
   * @param choiceId the modifier choice
   * @param groupName the group's name, such as "Size"
   * @param choiceName the choice's name, such as "Large"
   * @param priceDelta what the choice added to the price
   */
  public record Modifier(
      UUID choiceId, String groupName, String choiceName, BigDecimal priceDelta) {

    /** Checks the parts. */
    public Modifier {
      Objects.requireNonNull(choiceId, "choiceId");
      Objects.requireNonNull(groupName, "groupName");
      Objects.requireNonNull(choiceName, "choiceName");
      Objects.requireNonNull(priceDelta, "priceDelta");
    }
  }
}

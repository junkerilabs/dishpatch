package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.pricing.PricedLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One line of an order being placed, with the menu details to snapshot and its priced amounts.
 *
 * @param menuItemId the menu item, or {@code null} for one that staff named themselves
 * @param itemName the item's name as the customer saw it
 * @param itemPrice the item's price, before modifiers
 * @param modifiers the chosen modifier choices
 * @param specialInstructions the customer's note for the kitchen, saved as typed (BR-012); empty
 *     for none
 * @param priced the line as the pricing calculator priced it
 * @param station the kitchen station that makes it, or empty when it is for expo alone (KAN-369)
 * @param service for whom at the table it is, and with which course
 */
public record NewOrderLine(
    @Nullable UUID menuItemId,
    String itemName,
    BigDecimal itemPrice,
    List<Modifier> modifiers,
    String specialInstructions,
    PricedLine priced,
    Optional<Station> station,
    LineService service) {

  /** Checks the parts and copies the modifiers. */
  public NewOrderLine {
    Objects.requireNonNull(itemName, "itemName");
    Objects.requireNonNull(itemPrice, "itemPrice");
    modifiers = List.copyOf(modifiers);
    Objects.requireNonNull(specialInstructions, "specialInstructions");
    Objects.requireNonNull(priced, "priced");
    Objects.requireNonNull(station, "station");
    Objects.requireNonNull(service, "service");
  }

  /**
   * A line for the whole table that is made at once.
   *
   * @param menuItemId the menu item, or {@code null} for one that staff named themselves
   * @param itemName the item's name as the customer saw it
   * @param itemPrice the item's price, before modifiers
   * @param modifiers the chosen modifier choices
   * @param specialInstructions the customer's note for the kitchen; empty for none
   * @param priced the line as the pricing calculator priced it
   * @param station the kitchen station that makes it, or empty when it is for expo alone
   */
  public NewOrderLine(
      @Nullable UUID menuItemId,
      String itemName,
      BigDecimal itemPrice,
      List<Modifier> modifiers,
      String specialInstructions,
      PricedLine priced,
      Optional<Station> station) {
    this(
        menuItemId,
        itemName,
        itemPrice,
        modifiers,
        specialInstructions,
        priced,
        station,
        LineService.NONE);
  }

  /**
   * A line that no station makes.
   *
   * @param menuItemId the menu item
   * @param itemName the item's name as the customer saw it
   * @param itemPrice the item's price, before modifiers
   * @param modifiers the chosen modifier choices
   * @param specialInstructions the customer's note for the kitchen; empty for none
   * @param priced the line as the pricing calculator priced it
   */
  public NewOrderLine(
      UUID menuItemId,
      String itemName,
      BigDecimal itemPrice,
      List<Modifier> modifiers,
      String specialInstructions,
      PricedLine priced) {
    this(menuItemId, itemName, itemPrice, modifiers, specialInstructions, priced, Optional.empty());
  }

  /**
   * This line, served another way.
   *
   * @param service for whom it is, and with which course
   * @return the line
   */
  public NewOrderLine served(LineService service) {
    return new NewOrderLine(
        menuItemId, itemName, itemPrice, modifiers, specialInstructions, priced, station, service);
  }

  /**
   * A chosen modifier, with its names and price as the customer saw them.
   *
   * @param choiceId the modifier choice, or {@code null} for what staff leave out of the dish
   * @param groupName the group's name, such as "Size"
   * @param choiceName the choice's name, such as "Large"
   * @param priceDelta what the choice added to the price
   */
  public record Modifier(
      @Nullable UUID choiceId, String groupName, String choiceName, BigDecimal priceDelta) {

    /** Checks the parts. */
    public Modifier {
      Objects.requireNonNull(groupName, "groupName");
      Objects.requireNonNull(choiceName, "choiceName");
      Objects.requireNonNull(priceDelta, "priceDelta");
    }
  }
}

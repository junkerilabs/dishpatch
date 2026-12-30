package dev.manish.dishpatch.cart;

import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A cart that passed every check, with the names and prices the customer saw, ready to be priced
 * and written as an order.
 *
 * @param locationId the location
 * @param fulfillment pickup or delivery
 * @param lines the lines, in the cart's order
 * @param subtotal the lines' total, before tax, fees, tip and coupon
 * @param deliveryFee the delivery fee where the order goes; zero for pickup
 * @param deliveryZoneId the delivery zone the place is in, or {@code null} for pickup
 * @param kitchenAt when the kitchen has to start an order for a later time, or {@code null} for as
 *     soon as possible
 * @param cateringDate the date a catering order counts under (KAN-304), or {@code null} for an
 *     everyday order
 */
public record CheckedCart(
    UUID locationId,
    Fulfillment fulfillment,
    List<Line> lines,
    Money subtotal,
    Money deliveryFee,
    UUID deliveryZoneId,
    Instant kitchenAt,
    LocalDate cateringDate) {

  /** Copies the lines. */
  public CheckedCart {
    lines = List.copyOf(lines);
  }

  /**
   * The lines as the pricing calculator takes them.
   *
   * @return one price line per cart line
   */
  public List<PriceLine> priceLines() {
    return lines.stream().map(Line::priceLine).toList();
  }

  /**
   * A checked line.
   *
   * @param itemId the menu item, or {@code null} for a custom one
   * @param categoryId the item's category, which coupons can target, or {@code null} for a custom
   *     item
   * @param itemName its name as the customer saw it
   * @param itemPrice its price at the location, before choices
   * @param quantity how many units
   * @param choices the choices made, in the item's group order
   * @param specialInstructions the customer's note, as typed; empty for none
   */
  public record Line(
      @Nullable UUID itemId,
      @Nullable UUID categoryId,
      String itemName,
      Money itemPrice,
      int quantity,
      List<Choice> choices,
      String specialInstructions) {

    /** Copies the choices. */
    public Line {
      choices = List.copyOf(choices);
    }

    /**
     * The line as the pricing calculator takes it.
     *
     * @return the price line
     */
    public PriceLine priceLine() {
      return new PriceLine(itemPrice, choices.stream().map(Choice::priceDelta).toList(), quantity);
    }
  }

  /**
   * A choice made for a line.
   *
   * @param choiceId the modifier choice
   * @param groupName its group's name, such as "Size"
   * @param choiceName its name, such as "Large"
   * @param priceDelta what it adds to the unit price
   */
  public record Choice(UUID choiceId, String groupName, String choiceName, Money priceDelta) {}
}

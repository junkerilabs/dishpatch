package dev.manish.dishpatch.cart;

import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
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
   * The same cart at the prices staff sold it for, where they differ from the menu's (KAN-382).
   *
   * @param unitPrices what one of each line was sold for, its choices included, in the order of the
   *     lines; empty for a line that keeps the menu's price
   * @return the cart at those prices
   */
  public CheckedCart soldAt(List<Optional<BigDecimal>> unitPrices) {
    List<Line> sold = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      Line line = lines.get(i);
      sold.add(unitPrices.get(i).map(line::soldAt).orElse(line));
    }
    return new CheckedCart(
        locationId,
        fulfillment,
        sold,
        sold.stream()
            .map(line -> line.priceLine().lineTotal())
            .reduce(Money::plus)
            .orElse(subtotal),
        deliveryFee,
        deliveryZoneId,
        kitchenAt,
        cateringDate);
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

    /** The choices keep the menu's prices as long as the item then costs something. */
    private Line soldAt(BigDecimal unitPrice) {
      Money none = Money.zero(itemPrice.currency());
      Money unit = new Money(unitPrice, itemPrice.currency());
      Money ofChoices = choices.stream().map(Choice::priceDelta).reduce(none, Money::plus);
      boolean fits = !ofChoices.isGreaterThan(unit);
      return new Line(
          itemId,
          categoryId,
          itemName,
          fits ? unit.minus(ofChoices) : unit,
          quantity,
          fits ? choices : choices.stream().map(choice -> choice.at(none)).toList(),
          specialInstructions);
    }
  }

  /**
   * A choice made for a line, or something left out of it.
   *
   * @param choiceId the modifier choice, or {@code null} for what staff leave out (KAN-503)
   * @param groupName its group's name, such as "Size"
   * @param choiceName its name, such as "Large"
   * @param priceDelta what it adds to the unit price
   */
  public record Choice(
      @Nullable UUID choiceId, String groupName, String choiceName, Money priceDelta) {

    /**
     * Something left out of a dish. Its name says so by itself, because kitchen screens and tickets
     * show names alone.
     *
     * @param what what to leave out, such as "Onion"
     * @param currency the location's currency
     * @return the choice, which costs nothing
     */
    public static Choice without(String what, Currency currency) {
      return new Choice(null, "Request", "NO %s".formatted(what.strip()), Money.zero(currency));
    }

    private Choice at(Money price) {
      return new Choice(choiceId, groupName, choiceName, price);
    }
  }
}

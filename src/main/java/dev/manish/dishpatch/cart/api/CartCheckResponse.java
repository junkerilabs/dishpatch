package dev.manish.dishpatch.cart.api;

import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A cart that passed every check, with the names and prices the order will be written with.
 *
 * @param fulfillment pickup or delivery
 * @param lines the lines, in the cart's order
 * @param subtotal the lines' total, before tax, fees, tip and coupon
 * @param deliveryFee the delivery fee; zero for pickup
 * @param deliveryZoneId the delivery zone the place is in, left out for pickup
 * @param creditCardSurcharge the surcharge a credit card payment adds, left out when the location
 *     adds none
 */
@Schema(name = "CartCheckResponse")
record CartCheckResponse(
    Fulfillment fulfillment,
    List<Line> lines,
    Money subtotal,
    Money deliveryFee,
    UUID deliveryZoneId,
    CreditCardSurchargeNotice creditCardSurcharge) {

  static CartCheckResponse from(CheckedCart cart, Optional<BigDecimal> surchargeRate) {
    return new CartCheckResponse(
        cart.fulfillment(),
        cart.lines().stream().map(Line::from).toList(),
        cart.subtotal(),
        cart.deliveryFee(),
        cart.deliveryZoneId(),
        surchargeRate
            .map(rate -> new CreditCardSurchargeNotice(rate, CreditCardSurcharge.disclosure(rate)))
            .orElse(null));
  }

  /**
   * The credit card surcharge, disclosed before the customer pays (KAN-238). Only a credit card
   * pays it, on the food subtotal after discounts; debit, prepaid and cards of unknown funding pay
   * none.
   *
   * @param rate the rate, such as {@code 0.029} for 2.9%
   * @param disclosure the words to show the customer
   */
  @Schema(name = "CreditCardSurchargeNotice")
  record CreditCardSurchargeNotice(
      @Schema(description = "The rate a credit card pays, such as 0.029 for 2.9%") BigDecimal rate,
      String disclosure) {}

  /**
   * A checked line.
   *
   * @param itemId the menu item
   * @param itemName its name
   * @param itemPrice its price before choices
   * @param quantity how many units
   * @param choices the choices made
   * @param unitPrice the item price plus every choice's price
   * @param lineTotal the unit price times the quantity
   */
  @Schema(name = "CartLineResponse")
  record Line(
      UUID itemId,
      String itemName,
      Money itemPrice,
      int quantity,
      List<Choice> choices,
      Money unitPrice,
      Money lineTotal) {

    static Line from(CheckedCart.Line line) {
      var priced = line.priceLine();
      return new Line(
          line.itemId(),
          line.itemName(),
          line.itemPrice(),
          line.quantity(),
          line.choices().stream()
              .map(choice ->
                  new Choice(
                      choice.choiceId(),
                      choice.groupName(),
                      choice.choiceName(),
                      choice.priceDelta()))
              .toList(),
          priced.unitPrice(),
          priced.lineTotal());
    }
  }

  /**
   * A choice made.
   *
   * @param choiceId the modifier choice
   * @param groupName its group's name
   * @param choiceName its name
   * @param priceDelta what it adds to the unit price
   */
  @Schema(name = "CartChoiceResponse")
  record Choice(UUID choiceId, String groupName, String choiceName, Money priceDelta) {}
}

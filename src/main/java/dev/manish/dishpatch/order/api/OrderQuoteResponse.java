package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.CheckoutPricing.OrderQuote;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;

/**
 * What an order would cost if it were placed now (KAN-309), in one currency. The amounts have the
 * names they have on the placed order's totals.
 *
 * @param currency the ISO 4217 code
 * @param subtotal the lines before discounts
 * @param discount what the coupon and the loyalty reward or points take off
 * @param tax the tax
 * @param restaurantFee the location's own fee, shown as "Restaurant fee"
 * @param serviceFee the Dishpatch fee the customer pays, shown as "Service fee"; zero when there is
 *     none
 * @param deliveryFee the delivery fee; zero for pickup
 * @param tip the tip
 * @param total what the customer pays, before any credit card surcharge
 * @param creditCardSurcharge what paying by credit card adds; absent when nothing is added
 * @param pointsToEarn the loyalty points the order would earn; absent when none can be earned here
 * @param serviceCharge the service charge for a large group at a table, before tax; zero for none
 * @param automaticDiscounts what comes off without a code, already part of discount; absent for
 *     none
 */
public record OrderQuoteResponse(
    String currency,
    BigDecimal subtotal,
    BigDecimal discount,
    BigDecimal tax,
    BigDecimal restaurantFee,
    BigDecimal serviceFee,
    BigDecimal deliveryFee,
    BigDecimal tip,
    @Schema(description = "What the customer pays, before any credit card surcharge")
        BigDecimal total,
    QuotedSurcharge creditCardSurcharge,
    @Schema(
            description =
                "The loyalty points this order would earn. For a guest, the points anyone signed in"
                    + " to the program earns at least; a member's tier or first order can add to"
                    + " them. A new member's welcome bonus comes on top. Left out when the program"
                    + " does not run at the location and for a member who left it",
            example = "16")
        Integer pointsToEarn,
    @Schema(description = "The restaurant's service charge for the table, before tax")
        BigDecimal serviceCharge,
    @Schema(
            description =
                "What comes off by itself, without a code, already part of discount; absent for"
                    + " nothing")
        List<OrderResponse.OrderAutomaticDiscount> automaticDiscounts) {

  static OrderQuoteResponse of(OrderQuote quote) {
    PriceBreakdown parts = quote.breakdown();
    return new OrderQuoteResponse(
        quote.total().currency().getCurrencyCode(),
        parts.subtotal().amount(),
        parts.discount().amount(),
        parts.tax().amount(),
        parts.restaurantFee().amount(),
        quote.serviceFee().amount(),
        parts.deliveryFee().amount(),
        parts.tip().amount(),
        quote.total().amount(),
        quote.creditCardSurcharge().map(QuotedSurcharge::of).orElse(null),
        quote.pointsToEarn().orElse(null),
        parts.serviceCharge().amount(),
        OrderResponse.OrderAutomaticDiscount.of(
            quote.automatic().stream()
                .map(off -> new OrderResponse.OrderAutomaticDiscount(off.name(), off.amount()))));
  }

  /**
   * What a credit card adds to the total (KAN-238). Whether the card is a credit card is known only
   * when the customer pays; debit and prepaid cards add nothing.
   *
   * @param rate the rate, such as {@code 0.029} for 2.9%
   * @param amount what a credit card pays on top of the total
   * @param disclosure the words to show the customer
   */
  public record QuotedSurcharge(
      @Schema(description = "The rate a credit card pays, such as 0.029 for 2.9%") BigDecimal rate,
      @Schema(description = "What a credit card pays on top of the total") BigDecimal amount,
      String disclosure) {

    static QuotedSurcharge of(CreditCardSurcharge surcharge) {
      return new QuotedSurcharge(
          surcharge.rate(),
          surcharge.amount().amount(),
          CreditCardSurcharge.disclosure(surcharge.rate()));
    }
  }
}

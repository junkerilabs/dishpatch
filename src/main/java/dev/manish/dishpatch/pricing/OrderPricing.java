package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The single pricing calculator for checkout quotes, saved orders and refunds. It holds no state
 * and calls nothing, so the same input always gives the same breakdown.
 *
 * <p>The rules, written down in ADR 0017:
 *
 * <ul>
 *   <li>A line total is the item price plus its modifiers, times the quantity; no rounding.
 *   <li>Tax is the subtotal less the discount (BR-017), the store coupon's and loyalty's together
 *       (ADR 0018), times the location's rate, rounded once to the cent, half up (BR-013). Prices
 *       never include tax (BR-018).
 *   <li>A staff discount (KAN-376) comes off after the coupon and loyalty, and before the tax. It
 *       takes at most what they left.
 *   <li>What staff take off one line (KAN-490) comes off before every discount of the order, which
 *       the lines then share by what is left of each.
 *   <li>The restaurant fee, delivery fee and tip are not taxed, and the discount never reduces
 *       them.
 *   <li>A service charge (KAN-492) is a percent of the subtotal less the discount. It is taxed only
 *       where the owner says so, together with the food, and that tax is no part of a dish's share.
 *   <li>The total is added up from the rounded parts.
 * </ul>
 */
@Component
public final class OrderPricing {

  /**
   * Prices an order.
   *
   * @param request the lines, fulfillment, location charges, discount and tip
   * @return the breakdown and each priced line
   * @throws DomainException with {@link PricingErrorCode#DELIVERY_NOT_OFFERED} for a delivery order
   *     at a location that does not deliver
   * @throws IllegalArgumentException if the discounts are more than the subtotal, or the amounts
   *     are in different currencies
   */
  public PricedOrder price(PricingRequest request) {
    LocationCharges charges = request.charges();
    Currency currency = charges.restaurantFee().currency();
    List<Money> lineTotals = request.lines().stream().map(PriceLine::lineTotal).toList();
    Money subtotal = Money.zero(currency);
    Money discount = inCurrency(request.discount(), currency);
    List<Money> left = new ArrayList<>(lineTotals.size());
    for (int i = 0; i < lineTotals.size(); i++) {
      Money off = request.lines().get(i).off();
      subtotal = subtotal.plus(lineTotals.get(i));
      discount = discount.plus(off);
      left.add(lineTotals.get(i).minus(off));
    }
    if (discount.isGreaterThan(subtotal)) {
      throw new IllegalArgumentException("The discount cannot be more than the subtotal");
    }
    Money taxable = subtotal.minus(discount);
    Money foodTax = tax(taxable, charges.taxRate());
    Money serviceCharge =
        request.serviceCharge().map(charge -> charge.on(taxable)).orElse(Money.zero(currency));
    Money tax =
        request.serviceCharge().filter(ServiceCharge::taxed).isPresent()
            ? tax(taxable.plus(serviceCharge), charges.taxRate())
            : foodTax;
    final PriceBreakdown breakdown =
        new PriceBreakdown(
            subtotal,
            discount,
            tax,
            charges.restaurantFee(),
            deliveryFee(request.fulfillment(), charges),
            inCurrency(request.tip(), currency),
            serviceCharge);

    List<Money> orderShares = MoneyShares.split(request.discount(), left);
    List<Money> discountShares = new ArrayList<>(lineTotals.size());
    for (int i = 0; i < lineTotals.size(); i++) {
      discountShares.add(request.lines().get(i).off().plus(orderShares.get(i)));
    }
    List<Money> taxableLines = new ArrayList<>(lineTotals.size());
    for (int i = 0; i < lineTotals.size(); i++) {
      taxableLines.add(lineTotals.get(i).minus(discountShares.get(i)));
    }
    List<Money> taxShares = MoneyShares.split(foodTax, taxableLines);
    List<PricedLine> lines = new ArrayList<>(lineTotals.size());
    for (int i = 0; i < lineTotals.size(); i++) {
      PriceLine line = request.lines().get(i);
      lines.add(
          new PricedLine(
              line.unitPrice(),
              line.quantity(),
              lineTotals.get(i),
              discountShares.get(i),
              taxShares.get(i)));
    }
    return new PricedOrder(breakdown, lines);
  }

  /**
   * Checks a tip as the customer sent it.
   *
   * @param amount the tip
   * @param currency the order's currency
   * @return the tip as money
   * @throws DomainException with {@link PricingErrorCode#NEGATIVE_TIP} for a tip below zero, or
   *     {@link PricingErrorCode#TIP_SCALE} for one with more decimal places than the currency has
   *     (BR-019)
   */
  public Money tip(BigDecimal amount, Currency currency) {
    if (amount.signum() < 0) {
      throw new DomainException(PricingErrorCode.NEGATIVE_TIP, "The tip cannot be negative.");
    }
    if (amount.stripTrailingZeros().scale() > currency.getDefaultFractionDigits()) {
      throw new DomainException(
          PricingErrorCode.TIP_SCALE,
          "The tip can have at most " + currency.getDefaultFractionDigits() + " decimal places.");
    }
    return new Money(amount, currency);
  }

  /**
   * What a staff discount takes off: the percent of what is left of the food and drink after the
   * other discounts, rounded down to the cent like a coupon's (BR-011), or the amount. It never
   * takes more than is left, so an order never comes to less than its fees.
   *
   * @param discount the share or amount
   * @param left the subtotal less the coupon and loyalty discounts
   * @return the amount off
   */
  public Money staffDiscount(StaffDiscount discount, Money left) {
    int scale = left.currency().getDefaultFractionDigits();
    BigDecimal off =
        discount.unit() == StaffDiscount.Unit.PERCENT
            ? left.amount()
                .multiply(discount.value())
                .divide(BigDecimal.valueOf(100), scale, RoundingMode.DOWN)
            : discount.value();
    return new Money(off.min(left.amount()), left.currency());
  }

  /**
   * Tax on an amount: the amount times the rate, rounded once to the cent, half up (BR-013).
   *
   * @param taxable the amount that is taxed
   * @param rate the tax rate as a fraction
   * @return the tax
   */
  public Money tax(Money taxable, BigDecimal rate) {
    int scale = taxable.currency().getDefaultFractionDigits();
    return new Money(
        taxable.amount().multiply(rate).setScale(scale, RoundingMode.HALF_UP), taxable.currency());
  }

  /**
   * Checks that an amount is in the order's currency.
   *
   * @param amount the amount
   * @param currency the order's currency
   * @return the amount
   * @throws IllegalArgumentException if the currencies differ
   */
  private static Money inCurrency(Money amount, Currency currency) {
    if (!amount.currency().equals(currency)) {
      throw new IllegalArgumentException(
          "Expected "
              + currency.getCurrencyCode()
              + ", was "
              + amount.currency().getCurrencyCode());
    }
    return amount;
  }

  /**
   * The delivery fee: the location's flat fee for delivery, none for any other order.
   *
   * @param fulfillment pickup, delivery or for here
   * @param charges the location's charges
   * @return the fee
   * @throws DomainException with {@link PricingErrorCode#DELIVERY_NOT_OFFERED} for a delivery order
   *     at a location that does not deliver
   */
  private static Money deliveryFee(Fulfillment fulfillment, LocationCharges charges) {
    if (fulfillment != Fulfillment.DELIVERY) {
      return Money.zero(charges.deliveryFee().currency());
    }
    if (!charges.deliveryOffered()) {
      throw new DomainException(
          PricingErrorCode.DELIVERY_NOT_OFFERED, "This location does not deliver.");
    }
    return charges.deliveryFee();
  }
}

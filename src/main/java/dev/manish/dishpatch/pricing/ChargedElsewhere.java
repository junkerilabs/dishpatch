package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What another shop charged for an order it priced itself (KAN-435), such as a marketplace or
 * another till. Nothing is worked out again: the total is the one the guest paid there, and the
 * lines, tax and tip are as that shop gave them. What its parts leave unexplained goes to the
 * restaurant fee, or to the discount when the parts come to more than the total, so an order is
 * never refused over a sum that somebody else made.
 *
 * @param lines the lines at that shop's prices
 * @param discount what it took off
 * @param tax the tax it charged
 * @param tip the tip
 * @param total what the guest pays there
 */
public record ChargedElsewhere(
    List<PriceLine> lines, Money discount, Money tax, Money tip, Money total) {

  /**
   * Checks the parts and copies the lines.
   *
   * @throws IllegalArgumentException if there are no lines or an amount is below zero
   */
  public ChargedElsewhere {
    lines = List.copyOf(lines);
    if (lines.isEmpty()) {
      throw new IllegalArgumentException("An order needs at least one line");
    }
    for (Money amount : List.of(discount, tax, tip, total)) {
      if (Objects.requireNonNull(amount, "amount").isNegative()) {
        throw new IllegalArgumentException("No part of an order is below zero");
      }
    }
  }

  /**
   * The order as it is stored, with parts that add up to the total.
   *
   * @return the amounts and each line with its share of the discount and the tax
   */
  public PricedOrder priced() {
    Money none = Money.zero(total.currency());
    List<Money> lineTotals = lines.stream().map(PriceLine::lineTotal).toList();
    Money subtotal = lineTotals.stream().reduce(none, Money::plus);
    // A discount can also cover fees there; here it covers the food at most.
    Money off = smaller(discount, subtotal);
    Money parts = subtotal.minus(off).plus(tax).plus(tip);
    final Money fee = total.isGreaterThan(parts) ? total.minus(parts) : none;
    Money over = parts.isGreaterThan(total) ? parts.minus(total) : none;
    // Too much is taken off the food first, then the tip, then the tax. Together they are the
    // parts, and the total is not below zero, so nothing is left over.
    Money offFood = smaller(over, subtotal.minus(off));
    over = over.minus(offFood);
    Money offTip = smaller(over, tip);
    over = over.minus(offTip);
    off = off.plus(offFood);
    Money taxLeft = tax.minus(over);
    return new PricedOrder(
        new PriceBreakdown(subtotal, off, taxLeft, fee, none, tip.minus(offTip)),
        shared(lineTotals, off, taxLeft));
  }

  private List<PricedLine> shared(List<Money> lineTotals, Money off, Money taxLeft) {
    List<Money> discountShares = MoneyShares.split(off, lineTotals);
    Money one = new Money(BigDecimal.ONE, taxLeft.currency());
    boolean free = lineTotals.stream().allMatch(Money.zero(taxLeft.currency())::equals);
    // Tax on food that was free there falls on every line alike.
    List<Money> taxShares =
        MoneyShares.split(
            taxLeft, free ? lineTotals.stream().map(line -> one).toList() : lineTotals);
    List<PricedLine> priced = new ArrayList<>(lines.size());
    for (int i = 0; i < lines.size(); i++) {
      PriceLine line = lines.get(i);
      priced.add(
          new PricedLine(
              line.unitPrice(),
              line.quantity(),
              lineTotals.get(i),
              discountShares.get(i),
              taxShares.get(i)));
    }
    return priced;
  }

  private static Money smaller(Money one, Money other) {
    return one.isGreaterThan(other) ? other : one;
  }
}

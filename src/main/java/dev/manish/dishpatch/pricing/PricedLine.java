package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;

/**
 * One priced line, with its share of the order's discount and tax. The shares of all lines add up
 * exactly to the order's discount and tax, so an item refund can pay back a line's share.
 *
 * @param unitPrice the item price plus its modifiers
 * @param quantity the number of units
 * @param lineTotal the unit price times the quantity
 * @param discountShare the line's share of the order's discount
 * @param taxShare the line's share of the order's tax
 */
public record PricedLine(
    Money unitPrice, int quantity, Money lineTotal, Money discountShare, Money taxShare) {

  /** Checks that every part is present. */
  public PricedLine {
    Objects.requireNonNull(unitPrice, "unitPrice");
    Objects.requireNonNull(lineTotal, "lineTotal");
    Objects.requireNonNull(discountShare, "discountShare");
    Objects.requireNonNull(taxShare, "taxShare");
  }
}

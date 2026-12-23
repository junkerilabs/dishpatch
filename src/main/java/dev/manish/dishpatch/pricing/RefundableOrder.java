package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What a refund is worked out from: the order's stored breakdown and lines, and what was already
 * paid back. Never current menu prices.
 *
 * @param subtotal the order's item value before discount, tax and fees
 * @param tax the order's tax
 * @param discount the order's discount
 * @param total what the customer paid
 * @param refunded what was already paid back, by any kind of refund
 * @param lines the order's lines with the units already refunded
 * @param onlineOrderingFee the online ordering fee the order kept when it was placed (KAN-230);
 *     item refunds give back its share (KAN-226)
 * @param creditCardSurcharge the credit card surcharge the order paid (KAN-238), zero for none
 */
public record RefundableOrder(
    Money subtotal,
    Money tax,
    Money discount,
    Money total,
    Money refunded,
    List<Line> lines,
    Money onlineOrderingFee,
    Money creditCardSurcharge) {

  /**
   * An order that kept no online ordering fee and paid no credit card surcharge.
   *
   * @param subtotal the order's item value before discount, tax and fees
   * @param tax the order's tax
   * @param discount the order's discount
   * @param total what the customer paid
   * @param refunded what was already paid back, by any kind of refund
   * @param lines the order's lines with the units already refunded
   */
  public RefundableOrder(
      Money subtotal, Money tax, Money discount, Money total, Money refunded, List<Line> lines) {
    this(
        subtotal,
        tax,
        discount,
        total,
        refunded,
        lines,
        total == null ? null : Money.zero(total.currency()),
        total == null ? null : Money.zero(total.currency()));
  }

  /**
   * Checks the parts and keeps a copy of the lines.
   *
   * @throws NullPointerException if a part is null
   * @throws IllegalArgumentException if the refunded amount is negative or above the total
   */
  public RefundableOrder {
    Objects.requireNonNull(subtotal, "subtotal");
    Objects.requireNonNull(tax, "tax");
    Objects.requireNonNull(discount, "discount");
    Objects.requireNonNull(total, "total");
    Objects.requireNonNull(refunded, "refunded");
    Objects.requireNonNull(creditCardSurcharge, "creditCardSurcharge");
    lines = List.copyOf(lines);
    Objects.requireNonNull(onlineOrderingFee, "onlineOrderingFee");
    if (refunded.isNegative() || refunded.isGreaterThan(total)) {
      throw new IllegalArgumentException("refunded must be between zero and the total");
    }
  }

  /**
   * What is left to pay back.
   *
   * @return the total less earlier refunds
   */
  public Money remaining() {
    return total.minus(refunded);
  }

  /**
   * One order line.
   *
   * @param lineId the line
   * @param unitPrice the price of one unit with its modifiers, as stored on the order
   * @param quantity the units ordered
   * @param refundedUnits the units already refunded
   */
  public record Line(UUID lineId, Money unitPrice, int quantity, int refundedUnits) {

    /**
     * Checks the parts.
     *
     * @throws NullPointerException if the line or price is null
     * @throws IllegalArgumentException if the quantity is below one or the refunded units are
     *     outside zero to the quantity
     */
    public Line {
      Objects.requireNonNull(lineId, "lineId");
      Objects.requireNonNull(unitPrice, "unitPrice");
      if (quantity < 1 || refundedUnits < 0 || refundedUnits > quantity) {
        throw new IllegalArgumentException("refunded units must be between zero and the quantity");
      }
    }

    /** The units still refundable. */
    int unitsLeft() {
      return quantity - refundedUnits;
    }
  }
}

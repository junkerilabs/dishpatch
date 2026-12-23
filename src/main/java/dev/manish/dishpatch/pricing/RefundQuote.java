package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A refund worked out and checked, ready to be sent to the payment provider.
 *
 * @param amount what goes back to the customer
 * @param itemValue for an item refund, the value of the units; zero for an amount refund
 * @param taxShare for an item refund, the units' share of the order's tax; zero otherwise
 * @param discountShare for an item refund, the units' share of the order's discount; zero otherwise
 * @param creditCardSurchargeShare for an item refund, the units' share of the credit card surcharge
 *     the order paid (KAN-238); zero otherwise
 * @param units for an item refund, the units per line; empty otherwise
 * @param allItemsRefunded for an item refund, whether every unit of the order is then refunded;
 *     false for an amount refund
 * @param paidBackInFull whether the customer then has everything back, fees and tip included, which
 *     makes the order's payment refunded rather than partly refunded
 * @param feeShare for an item refund, the units' share of the online ordering fee (KAN-226); zero
 *     otherwise
 */
public record RefundQuote(
    Money amount,
    Money itemValue,
    Money taxShare,
    Money discountShare,
    Money creditCardSurchargeShare,
    Map<UUID, Integer> units,
    boolean allItemsRefunded,
    boolean paidBackInFull,
    Money feeShare) {

  /**
   * Keeps a copy of the units.
   *
   * @param amount what goes back
   * @param itemValue the units' value
   * @param taxShare their share of tax
   * @param discountShare their share of discount
   * @param creditCardSurchargeShare their share of the credit card surcharge
   * @param units the units per line
   * @param allItemsRefunded whether every unit is then refunded
   * @param paidBackInFull whether everything is then paid back
   * @param feeShare their share of the online ordering fee
   */
  public RefundQuote {
    units = Map.copyOf(units);
    Objects.requireNonNull(feeShare, "feeShare");
  }

  /**
   * A refund that carries no share of the online ordering fee or the credit card surcharge.
   *
   * @param amount what goes back
   * @param itemValue the units' value
   * @param taxShare their share of tax
   * @param discountShare their share of discount
   * @param units the units per line
   * @param allItemsRefunded whether every unit is then refunded
   * @param paidBackInFull whether everything is then paid back
   */
  public RefundQuote(
      Money amount,
      Money itemValue,
      Money taxShare,
      Money discountShare,
      Map<UUID, Integer> units,
      boolean allItemsRefunded,
      boolean paidBackInFull) {
    this(
        amount,
        itemValue,
        taxShare,
        discountShare,
        Money.zero(amount.currency()),
        units,
        allItemsRefunded,
        paidBackInFull,
        Money.zero(amount.currency()));
  }
}

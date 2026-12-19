package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits an amount into shares in proportion to weights, so the shares always add up to the amount.
 *
 * <p>Each share is the difference between two rounded running totals: the share of everything up to
 * and including this weight, less the share of everything before it, each rounded half up to the
 * cent. Rounding the running total rather than each share means no cent is lost or invented, and an
 * amount split in steps (one unit refunded, then another) gives the same total as splitting it all
 * at once (ADR 0017).
 */
public final class MoneyShares {

  /** Not instantiated; the methods are static. */
  private MoneyShares() {}

  /**
   * Splits an amount across weights.
   *
   * @param amount the amount to split
   * @param weights the weights, such as line totals, in the amount's currency and none negative
   * @return one share per weight, in the same order, adding up exactly to the amount; all zero when
   *     the weights add up to zero
   */
  public static List<Money> split(Money amount, List<Money> weights) {
    Money whole = Money.zero(amount.currency());
    for (Money weight : weights) {
      whole = whole.plus(weight);
    }
    List<Money> shares = new ArrayList<>(weights.size());
    Money runningWeight = Money.zero(amount.currency());
    Money allocated = Money.zero(amount.currency());
    for (Money weight : weights) {
      runningWeight = runningWeight.plus(weight);
      Money upToHere = shareOf(amount, runningWeight, whole);
      shares.add(upToHere.minus(allocated));
      allocated = upToHere;
    }
    return List.copyOf(shares);
  }

  /**
   * The share of an amount that a part of a whole carries, rounded half up to the cent.
   *
   * @param amount the amount being shared, such as an order's tax
   * @param part the part, such as the value of the units refunded so far
   * @param whole the whole, such as the order's subtotal
   * @return {@code amount * part / whole}, rounded half up; zero when the whole is zero
   */
  public static Money shareOf(Money amount, Money part, Money whole) {
    if (whole.amount().signum() == 0) {
      return Money.zero(amount.currency());
    }
    if (part.isGreaterThan(whole) || part.isNegative()) {
      throw new IllegalArgumentException("The part must be between zero and the whole");
    }
    int scale = amount.currency().getDefaultFractionDigits();
    BigDecimal share =
        amount.amount().multiply(part.amount()).divide(whole.amount(), scale, RoundingMode.HALF_UP);
    return new Money(share, amount.currency());
  }
}

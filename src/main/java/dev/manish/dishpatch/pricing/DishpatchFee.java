package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;
import java.util.Optional;

/**
 * The Dishpatch fee an order owes before any cap, as a location's fee policy answers it (KAN-218).
 * It may be zero, and then says why, so nothing assumes every card order has a Dishpatch fee.
 *
 * @param amount the fee from the tier in effect, or zero
 * @param noFee why there is no fee, or empty when the tier's fee applies
 */
public record DishpatchFee(Money amount, Optional<NoFee> noFee) {

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if the amount is negative, or a reason comes with a fee
   */
  public DishpatchFee {
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(noFee, "noFee");
    if (amount.isNegative()) {
      throw new IllegalArgumentException("A platform fee cannot be negative");
    }
    if (noFee.isPresent() && amount.amount().signum() != 0) {
      throw new IllegalArgumentException("A fee that does not apply must be zero");
    }
  }

  /**
   * The tier's fee.
   *
   * @param amount the fee from the tier in effect
   * @return the fee
   */
  public static DishpatchFee of(Money amount) {
    return new DishpatchFee(amount, Optional.empty());
  }

  /**
   * No fee, for a reason.
   *
   * @param reason why
   * @param zero a zero amount in the order's currency
   * @return the fee
   */
  public static DishpatchFee none(NoFee reason, Money zero) {
    return new DishpatchFee(zero, Optional.of(reason));
  }

  /**
   * This fee for an order at a location whose monthly plan turns the fee off (KAN-233).
   *
   * @return no fee, for the reason it already had or else because it is waived
   */
  public DishpatchFee waived() {
    return noFee.isPresent() ? this : none(NoFee.WAIVED, Money.zero(amount.currency()));
  }

  /** Why an order owes no Dishpatch fee. */
  public enum NoFee {

    /** Paid in cash, so there is no card charge (product owner, Dec 21). */
    CASH,

    /** Discounts bring the total to zero, so there is no card charge. */
    ZERO_TOTAL,

    /**
     * The location's monthly plan turns the Dishpatch fee off (KAN-233); card processing is still
     * paid as the fee payer says.
     */
    WAIVED;

    /**
     * Whether the order still has a card charge.
     *
     * @return false for cash and zero-total orders
     */
    public boolean charged() {
      return this == WAIVED;
    }
  }
}

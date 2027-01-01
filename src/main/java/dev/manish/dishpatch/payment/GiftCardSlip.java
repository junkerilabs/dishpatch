package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.Money;
import java.util.Optional;

/**
 * What the slip of a gift card says (KAN-500).
 *
 * @param code the card's code, in groups of four; it is money to whoever reads it
 * @param balance what is left on it
 * @param recipient whom it is for
 */
public record GiftCardSlip(String code, Money balance, Optional<String> recipient) {

  /** Leaves the code out, so that no log holds it. */
  @Override
  public String toString() {
    return "GiftCardSlip[balance=" + balance + "]";
  }
}

package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Objects;

/**
 * A credit card surcharge (fee-payer option 3, KAN-238): shown as its own "Credit card surcharge
 * (X%)" line and kept on the order as its snapshot.
 *
 * @param funding how the card is funded
 * @param rate the rate applied, as a fraction such as {@code 0.029}; zero when no surcharge applies
 * @param base what the rate applies to: the food subtotal after discounts, without tax, tip,
 *     delivery or the service fee
 * @param amount the surcharge, rounded half up to the cent; zero when none applies
 */
public record CreditCardSurcharge(CardFunding funding, BigDecimal rate, Money base, Money amount) {

  /** Checks the parts agree. */
  public CreditCardSurcharge {
    Objects.requireNonNull(funding, "funding");
    Objects.requireNonNull(rate, "rate");
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(amount, "amount");
    if (rate.signum() < 0 || rate.compareTo(BigDecimal.ONE) >= 0) {
      throw new IllegalArgumentException("A surcharge rate must be from 0 up to 1");
    }
    if (base.isNegative() || amount.isNegative()) {
      throw new IllegalArgumentException("A surcharge and its base cannot be negative");
    }
  }

  /**
   * No surcharge on this order, such as for options 1 and 2 or a cash order.
   *
   * @param base the order's food subtotal after discounts
   * @return a zero surcharge
   */
  public static CreditCardSurcharge none(Money base) {
    return new CreditCardSurcharge(
        CardFunding.UNKNOWN, BigDecimal.ZERO, base, Money.zero(base.currency()));
  }

  /**
   * The surcharge on a card payment: on a credit card, the lowest of the given caps times the base,
   * rounded half up to the cent; on any other card, none. The caps are the location's processing
   * rate, the card networks' cap, the state's cap and the restaurant's cost of acceptance, each as
   * a fraction; null caps (no state cap, no documented cost) are left out.
   *
   * @param funding how the card is funded
   * @param base the food subtotal after discounts, without tax, tip, delivery or the service fee
   * @param caps the rates the surcharge may not exceed; the processing rate is always one of them
   * @return the surcharge
   */
  public static CreditCardSurcharge on(
      CardFunding funding, Money base, Collection<BigDecimal> caps) {
    Objects.requireNonNull(funding, "funding");
    BigDecimal rate =
        caps.stream()
            .filter(Objects::nonNull)
            .min(BigDecimal::compareTo)
            .orElseThrow(() -> new IllegalArgumentException("A surcharge needs a rate cap"));
    if (!funding.surchargeable() || base.amount().signum() == 0) {
      return new CreditCardSurcharge(funding, BigDecimal.ZERO, base, Money.zero(base.currency()));
    }
    BigDecimal amount =
        base.amount()
            .multiply(rate)
            .setScale(base.currency().getDefaultFractionDigits(), RoundingMode.HALF_UP);
    return new CreditCardSurcharge(funding, rate, base, new Money(amount, base.currency()));
  }

  /**
   * What the checkout says before the customer pays, in the words the big point-of-sale providers
   * use (KAN-238): the rate, that it is not above the cost of acceptance, and that debit and
   * prepaid cards pay none.
   *
   * @param rate the rate a credit card pays, such as {@code 0.029}
   * @return the disclosure, such as "A 2.9% surcharge is added to credit card payments..."
   */
  public static String disclosure(BigDecimal rate) {
    String percent = rate.movePointRight(2).stripTrailingZeros().toPlainString();
    return ("A %s%% surcharge is added to credit card payments. It is not greater than our cost of"
            + " accepting credit cards. Debit and prepaid cards are not surcharged.")
        .formatted(percent);
  }
}

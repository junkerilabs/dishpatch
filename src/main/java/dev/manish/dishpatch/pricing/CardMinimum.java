package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;

/**
 * The smallest amount Stripe charges a card, by currency (KAN-279), as listed at
 * docs.stripe.com/currencies on 2026-12-25. Stripe also applies the minimum of the currency an
 * account is paid out in, which it alone can check, so its own refusal is still handled where the
 * payment is made.
 */
public final class CardMinimum {

  /** What most currencies have, among them USD, CAD, AUD and EUR. */
  private static final BigDecimal USUAL = new BigDecimal("0.50");

  private static final Map<String, BigDecimal> OTHERS =
      Map.ofEntries(
          Map.entry("AED", new BigDecimal("2.00")),
          Map.entry("CZK", new BigDecimal("15.00")),
          Map.entry("DKK", new BigDecimal("2.50")),
          Map.entry("GBP", new BigDecimal("0.30")),
          Map.entry("HKD", new BigDecimal("4.00")),
          Map.entry("HUF", new BigDecimal("175.00")),
          Map.entry("MXN", new BigDecimal("10.00")),
          Map.entry("MYR", new BigDecimal("2.00")),
          Map.entry("NOK", new BigDecimal("3.00")),
          Map.entry("PLN", new BigDecimal("2.00")),
          Map.entry("RON", new BigDecimal("2.00")),
          Map.entry("SEK", new BigDecimal("3.00")),
          Map.entry("THB", new BigDecimal("10.00")));

  private CardMinimum() {}

  /**
   * The smallest card charge in a currency.
   *
   * @param currency the currency
   * @return the amount
   */
  public static Money of(Currency currency) {
    return new Money(OTHERS.getOrDefault(currency.getCurrencyCode(), USUAL), currency);
  }
}

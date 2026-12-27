package dev.manish.dishpatch.notification.application;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Locale;

/** How every email writes an amount: with its currency's sign and decimals, such as "$12.50". */
final class EmailMoney {

  private EmailMoney() {}

  /**
   * An amount in words a customer reads.
   *
   * @param amount the amount
   * @param currency its currency
   * @return the text
   */
  static String format(BigDecimal amount, Currency currency) {
    NumberFormat format = NumberFormat.getCurrencyInstance(Locale.US);
    format.setCurrency(currency);
    format.setMinimumFractionDigits(currency.getDefaultFractionDigits());
    format.setMaximumFractionDigits(currency.getDefaultFractionDigits());
    return format.format(amount);
  }
}

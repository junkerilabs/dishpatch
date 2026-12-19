package dev.manish.dishpatch.printing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Locale;

/** Small formatters shared by receipt and kitchen ticket layouts. */
public final class ReceiptFormats {

  /** Static helpers only. */
  private ReceiptFormats() {}

  /**
   * An amount in its currency, such as "$12.50". The amount comes from the order snapshot at the
   * currency's scale; printing never rounds, so an amount with more decimals is a bug upstream and
   * fails here rather than printing a different number.
   *
   * @throws ArithmeticException when the amount has more decimals than the currency allows
   */
  public static String money(BigDecimal amount, Currency currency, Locale locale) {
    int digits = currency.getDefaultFractionDigits();
    NumberFormat format = NumberFormat.getCurrencyInstance(locale);
    format.setCurrency(currency);
    format.setMinimumFractionDigits(digits);
    format.setMaximumFractionDigits(digits);
    return format.format(amount.setScale(digits, RoundingMode.UNNECESSARY));
  }
}

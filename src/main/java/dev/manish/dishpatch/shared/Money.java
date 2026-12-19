package dev.manish.dishpatch.shared;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * An amount of money in one currency, always held at the currency's number of decimal places.
 *
 * <p>The scale is fixed when the value is created, so {@code 12.5 USD} becomes {@code 12.50} and
 * every copy of the value prints the same way. An amount with more decimal places than the currency
 * allows is refused rather than rounded: rounding is a business decision that belongs to the code
 * that calculates the amount, which must state its rounding mode.
 *
 * <p>In JSON the value is {@code {"amount": "12.50", "currency": "USD"}}, with the amount as a
 * string so clients never parse it as a floating-point number.
 *
 * @param amount the amount, at the currency's scale
 * @param currency the ISO 4217 currency
 */
@Schema(name = "Money", description = "An amount in a currency, written as decimal strings")
public record Money(
    @Schema(type = "string", example = "12.50") BigDecimal amount,
    @Schema(type = "string", example = "USD") Currency currency) {

  /**
   * Creates a money value, setting the amount to the currency's scale.
   *
   * @throws IllegalArgumentException if the amount has more decimal places than the currency
   *     allows, or the currency has no fixed number of decimal places
   */
  public Money {
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(currency, "currency");
    int scale = currency.getDefaultFractionDigits();
    if (scale < 0) {
      throw new IllegalArgumentException(
          "Currency " + currency.getCurrencyCode() + " has no fixed number of decimal places");
    }
    if (amount.stripTrailingZeros().scale() > scale) {
      throw new IllegalArgumentException(
          "Amount "
              + amount.toPlainString()
              + " has more decimal places than "
              + currency.getCurrencyCode()
              + " allows ("
              + scale
              + ")");
    }
    amount = amount.setScale(scale, RoundingMode.UNNECESSARY);
  }

  /**
   * Creates a money value from a decimal string and a currency code.
   *
   * @param amount the amount as a plain decimal string, such as {@code "12.50"}
   * @param currencyCode the ISO 4217 code, such as {@code "USD"}
   * @return the money value
   */
  public static Money of(String amount, String currencyCode) {
    return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
  }
}

package dev.manish.dishpatch.platform.domain;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * Which currencies the platform bills plans in. Plan prices are stored with two decimals, so a
 * currency whose prices need more, such as KWD, is refused. Changing this limit also means widening
 * the {@code plans.price} column.
 */
public final class CurrencyPolicy {

  /** The most decimals a plan's currency may use; the scale of the {@code plans.price} column. */
  public static final int MAX_SUPPORTED_DECIMALS = 2;

  private CurrencyPolicy() {}

  /**
   * The number of decimals prices in a currency use, once checked against the limit.
   *
   * @param currency the currency
   * @return the currency's decimals, 0 for currencies without minor units
   * @throws IllegalArgumentException when the currency needs more decimals than plans store
   */
  public static int priceScale(Currency currency) {
    Objects.requireNonNull(currency, "currency");
    int scale = Math.max(currency.getDefaultFractionDigits(), 0);
    if (scale > MAX_SUPPORTED_DECIMALS) {
      throw new IllegalArgumentException(
          "Plans are priced in currencies with at most %d decimals, not %s"
              .formatted(MAX_SUPPORTED_DECIMALS, currency));
    }
    return scale;
  }

  /**
   * Checks an amount and sets it to the currency's scale.
   *
   * @param price the amount
   * @param currency the currency
   * @return the amount with as many decimals as the currency has
   * @throws IllegalArgumentException when the amount is missing, negative or finer than the
   *     currency allows, or the currency needs more decimals than plans store
   */
  public static BigDecimal price(BigDecimal price, Currency currency) {
    if (price == null || price.signum() < 0) {
      throw new IllegalArgumentException("A price is zero or more");
    }
    int scale = priceScale(currency);
    if (price.stripTrailingZeros().scale() > scale) {
      throw new IllegalArgumentException(
          "The price has more decimals than %s has".formatted(currency));
    }
    return price.setScale(scale);
  }
}

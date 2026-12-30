package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Currency;

/** Money and times as every tool writes them: text that means the same without its neighbours. */
public final class ToolText {

  private ToolText() {}

  /**
   * An amount with its currency.
   *
   * @param money the amount
   * @return such as {@code 12.50 USD}
   */
  public static String money(Money money) {
    return money(money.amount(), money.currency());
  }

  /**
   * An amount with its currency.
   *
   * @param amount the amount
   * @param currency the currency
   * @return such as {@code 12.50 USD}
   */
  public static String money(BigDecimal amount, Currency currency) {
    int digits = Math.max(amount.scale(), currency.getDefaultFractionDigits());
    return "%s %s".formatted(amount.setScale(digits).toPlainString(), currency.getCurrencyCode());
  }

  /**
   * A time on the clock of a place.
   *
   * @param at the time
   * @param zone the place's time zone, which the answer names beside it
   * @return such as {@code 2026-12-30T18:05-06:00}
   */
  public static String time(Instant at, ZoneId zone) {
    return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
        at.atZone(zone).toOffsetDateTime().truncatedTo(ChronoUnit.MINUTES));
  }
}

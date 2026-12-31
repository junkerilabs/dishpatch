package dev.manish.dishpatch.printing.domain;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Small formatters shared by receipt and kitchen ticket layouts. */
public final class ReceiptFormats {

  private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();
  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  // Patterns spelled out with plain spaces: the locale's own formats may use a narrow no-break
  // space before AM/PM, which receipt printers cannot print.
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MMM d", Locale.US);
  private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.US);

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

  /** An amount without its currency, such as "1,012.50", for a column of amounts. */
  public static String amount(BigDecimal amount, Currency currency, Locale locale) {
    int digits = currency.getDefaultFractionDigits();
    NumberFormat format = NumberFormat.getNumberInstance(locale);
    format.setMinimumFractionDigits(digits);
    format.setMaximumFractionDigits(digits);
    return format.format(amount.setScale(digits, RoundingMode.UNNECESSARY));
  }

  /**
   * A day and time in the location's time zone, such as "TUE, Oct 13, 9:27 PM", then shorter ways
   * to say it, so a layout can take the first that fits.
   */
  public static List<String> moment(Instant instant, ZoneId zone) {
    String day = WEEKDAY.format(instant.atZone(zone)).toUpperCase(Locale.ROOT);
    String date = date(instant, zone);
    String time = time(instant, zone);
    String shortTime = time.replace(" ", "");
    return List.of(
        "%s, %s, %s".formatted(day, date, time),
        "%s %s %s".formatted(day, date, shortTime),
        "%s %s".formatted(date, time),
        "%s %s".formatted(date, shortTime));
  }

  /** "9:27 PM" in the location's time zone. */
  public static String time(Instant instant, ZoneId zone) {
    return TIME.format(instant.atZone(zone));
  }

  /** "Oct 13" in the location's time zone. */
  public static String date(Instant instant, ZoneId zone) {
    return DATE.format(instant.atZone(zone));
  }

  /**
   * A stored E.164 number in its country's national form, such as "(484) 753-2984"; anything that
   * does not parse prints as stored.
   */
  public static String phone(String e164) {
    try {
      return PHONE_NUMBERS.format(PHONE_NUMBERS.parse(e164, null), PhoneNumberFormat.NATIONAL);
    } catch (NumberParseException e) {
      return e164;
    }
  }

  /** "James D.": first name and last initial, the way delivery apps print it. */
  public static String shortName(String name) {
    List<String> parts = words(name);
    if (parts.size() == 1) {
      return parts.getFirst();
    }
    return parts.getFirst() + " " + parts.getLast().charAt(0) + ".";
  }

  /** The words of a name, ignoring extra spaces. */
  private static List<String> words(String text) {
    return WHITESPACE.splitAsStream(text.strip()).toList();
  }
}

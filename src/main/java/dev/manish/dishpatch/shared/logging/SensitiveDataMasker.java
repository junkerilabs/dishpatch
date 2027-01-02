package dev.manish.dishpatch.shared.logging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes secrets and personal data from text before it is written to a log.
 *
 * <p>This is the safety net behind the rule that such data is never logged in the first place. It
 * masks bearer tokens and JWTs, values of secret-looking keys ({@code password=...}, {@code
 * "newPassword": "..."}), Stripe secrets, the login in a connection address, email addresses,
 * payment card numbers (digit runs that pass the Luhn check) and phone numbers written in
 * international ({@code +44 20 7946 0958}) or North American ({@code (212) 555-0100}) form. Dates,
 * times, durations and UUIDs are left alone.
 */
public final class SensitiveDataMasker {

  /** What a masked value is replaced with. */
  public static final String REPLACEMENT = "[masked]";

  // A name that ends in a secret-looking word, whatever comes before it: password, dbPassword,
  // X-Turnstile-Token, STRIPE_SECRET_KEY. The lookbehind starts each name once, so a long run of
  // name characters is read once.
  private static final String SECRET_KEY_NAME =
      "(?i)(?<![\\w.-])([\\w.-]*?(?:password|passwd|pwd|secret|token|authorization"
          + "|(?:api|access|secret|private|signing|encryption)[_-]?key))";
  // In JSON and other quoted text the value runs to its closing quote, spaces and escaped quotes
  // included. Possessive, so a long value never recurses.
  private static final Pattern QUOTED_SECRET =
      Pattern.compile(
          SECRET_KEY_NAME + "(\"?\\s*[=:]\\s*\")[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+(?=\")");
  private static final Pattern SECRET_ASSIGNMENT =
      Pattern.compile(
          SECRET_KEY_NAME + "(\"?\\s*[=:]\\s*\"?)((?:(?:bearer|basic)\\s+)?[^\\s\",;&]+)");
  // Stripe's secret and restricted keys, webhook signing secrets and the client secrets that let a
  // browser finish a payment: known by their shape, whatever name they are logged under.
  private static final Pattern STRIPE_SECRET =
      Pattern.compile(
          "\\b(?:(?:sk|rk)_(?:live|test)_\\w+|whsec_[\\w+/=]+|(?:pi|seti|cs)_\\w+_secret_\\w+)");

  // Codes and PINs people type. Only digits, so an error's code stays readable.
  private static final Pattern TYPED_CODE =
      Pattern.compile("(?i)(?<![\\w.-])(code|pin|otp|totp)(\"?\\s*[=:]\\s*\"?)\\d{4,10}(?!\\w)");

  // A private link's token, which stands in the path: a guest's order or booking, and a preview.
  private static final Pattern LINK_TOKEN =
      Pattern.compile("(/(?:lookup|links|previews)/)[\\w-]{20,}");

  /** The login in an address such as {@code postgresql://user:password@host}. */
  private static final Pattern URL_LOGIN = Pattern.compile("://[^\\s/@:]*+:[^\\s/@]++@");

  // Spring Boot's report for a setting that failed validation prints the value raw, quotes and
  // line breaks included, between the property name and its "Origin:" and "Reason:" lines. Those
  // lines can be faked from inside the value, so the mask runs from the value to the report's
  // "Action:" section, which Boot prints after every value, or to the end of the text.
  // Possessive quantifiers keep these linear: the name is one run of non-space characters, and
  // whether it names a secret is checked separately.
  private static final Pattern REPORTED_PROPERTY =
      Pattern.compile("(?i)Property:[ \\t]*+(\\S++)\\s++Value:[ \\t]*+");
  private static final Pattern SECRET_NAME = Pattern.compile("(?i)password|secret|token|key");
  private static final Pattern REPORT_ACTION = Pattern.compile("(?m)^[ \\t]*Action:");
  private static final Pattern BEARER =
      Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+");
  private static final Pattern JWT =
      Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
  // Matched only from the start of the local part, and the domain label by label with possessive
  // quantifiers, so a long run of address-like characters is read once and never recurses deeply.
  // A dot counts as a label separator only when another label follows it.
  private static final Pattern EMAIL =
      Pattern.compile(
          "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]++@"
              + "(?:[A-Za-z0-9-]++\\.(?=[A-Za-z0-9-]))++[A-Za-z]{2,}");
  // A UUID is matched whole first, and kept: the digits inside one can pass for a card number.
  private static final Pattern UUID_OR_CARD =
      Pattern.compile(
          "\\b\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}\\b"
              + "|(?<card>(?<![\\d-])\\d(?:[ -]?\\d){12,18}(?![\\d-]))");
  // A plus sign and 7 to 15 digits (the E.164 range). Each repetition takes exactly one digit after
  // at most one separator, so no run of digits can be split in more than one way.
  private static final Pattern INTERNATIONAL_PHONE =
      Pattern.compile("(?<![\\w+])\\+\\d(?:(?:[ .-]|\\)[ .-]?|[ .-]?\\()?\\d){6,14}(?!\\w)");
  private static final Pattern NORTH_AMERICAN_PHONE =
      Pattern.compile("(?<![\\w-])(?:\\(\\d{3}\\)\\s?|\\d{3}[ .-])\\d{3}[ .-]\\d{4}(?![\\w-])");

  /** Static helpers only. */
  private SensitiveDataMasker() {}

  /**
   * Masks every secret or personal value in the text.
   *
   * @param text the log text, possibly null
   * @return the text with sensitive values replaced by {@link #REPLACEMENT}, or null for null
   */
  public static String mask(String text) {
    if (text == null || text.isEmpty()) {
      return text;
    }
    String masked = maskRejectedSecret(text);
    masked = STRIPE_SECRET.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    masked = URL_LOGIN.matcher(masked).replaceAll("://" + REPLACEMENT + "@");
    masked =
        QUOTED_SECRET.matcher(masked).replaceAll("$1$2" + Matcher.quoteReplacement(REPLACEMENT));
    masked =
        SECRET_ASSIGNMENT
            .matcher(masked)
            .replaceAll("$1$2" + Matcher.quoteReplacement(REPLACEMENT));
    masked = TYPED_CODE.matcher(masked).replaceAll("$1$2" + Matcher.quoteReplacement(REPLACEMENT));
    masked = LINK_TOKEN.matcher(masked).replaceAll("$1" + Matcher.quoteReplacement(REPLACEMENT));
    masked = BEARER.matcher(masked).replaceAll("$1 " + Matcher.quoteReplacement(REPLACEMENT));
    masked = JWT.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    masked = EMAIL.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    masked = maskCards(masked);
    masked = INTERNATIONAL_PHONE.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    return NORTH_AMERICAN_PHONE.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
  }

  /**
   * Masks a secret setting in Spring Boot's startup failure report, from its value to the report's
   * {@code Action:} section. Its reason, and any settings listed after it, are masked too, because
   * the value can imitate those lines; settings listed before it stay visible.
   *
   * @param text the text to scan
   * @return the text with the rejected secret masked
   */
  private static String maskRejectedSecret(String text) {
    int valueStart = rejectedSecretValueStart(text);
    if (valueStart < 0) {
      return text;
    }
    int end = text.length();
    Matcher action = REPORT_ACTION.matcher(text);
    int from = valueStart;
    while (action.find(from)) {
      // The last Action: heading is Boot's own; an earlier one can only come from the value.
      end = action.start();
      from = action.end();
    }
    String tail = end < text.length() ? System.lineSeparator() + text.substring(end) : "";
    return text.substring(0, valueStart) + REPLACEMENT + tail;
  }

  /**
   * Finds the first setting in the report whose name looks like a secret.
   *
   * @param text the text to scan
   * @return where its value starts, or -1 when the report lists no such setting
   */
  private static int rejectedSecretValueStart(String text) {
    Matcher property = REPORTED_PROPERTY.matcher(text);
    while (property.find()) {
      if (SECRET_NAME.matcher(property.group(1)).find()) {
        return property.end();
      }
    }
    return -1;
  }

  /**
   * Masks digit runs that pass the Luhn check and leaves other long numbers, like ids, alone.
   *
   * @param text the text to scan
   * @return the text with card numbers masked
   */
  private static String maskCards(String text) {
    Matcher matcher = UUID_OR_CARD.matcher(text);
    StringBuilder result = new StringBuilder(text.length());
    while (matcher.find()) {
      String card = matcher.group("card");
      String replacement = card != null && passesLuhn(card) ? REPLACEMENT : matcher.group();
      matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
    }
    matcher.appendTail(result);
    return result.toString();
  }

  /** The Luhn check that every payment card number passes, which most other digit runs fail. */
  static boolean passesLuhn(String candidate) {
    int sum = 0;
    boolean doubleIt = false;
    for (int i = candidate.length() - 1; i >= 0; i--) {
      char c = candidate.charAt(i);
      if (c >= '0' && c <= '9') {
        int digit = c - '0';
        if (doubleIt) {
          digit *= 2;
          if (digit > 9) {
            digit -= 9;
          }
        }
        sum += digit;
        doubleIt = !doubleIt;
      }
    }
    return sum % 10 == 0;
  }
}

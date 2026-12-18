package dev.manish.dishpatch.shared.logging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes secrets and personal data from text before it is written to a log.
 *
 * <p>This is the safety net behind the rule that such data is never logged in the first place. It
 * masks bearer tokens and JWTs, values of secret-looking keys ({@code password=...}), email
 * addresses, payment card numbers (digit runs that pass the Luhn check) and phone numbers written
 * in international ({@code +44 20 7946 0958}) or North American ({@code (212) 555-0100}) form.
 * Dates, times, durations and UUIDs are left alone.
 */
public final class SensitiveDataMasker {

  /** What a masked value is replaced with. */
  public static final String REPLACEMENT = "[masked]";

  private static final Pattern SECRET_ASSIGNMENT =
      Pattern.compile(
          "(?i)\\b(password|passwd|pwd|secret|token|access_token|refresh_token|api[_-]?key"
              + "|authorization|client_secret)(\"?\\s*[=:]\\s*\"?)"
              + "((?:(?:bearer|basic)\\s+)?[^\\s\",;&]+)");
  // Spring Boot's report for a setting that failed validation prints the value raw on the line
  // after the property name, then "Origin:" and "Reason:" lines. Everything up to those lines is
  // the value, even when it holds quotes or line breaks.
  private static final Pattern REJECTED_SETTING =
      Pattern.compile(
          "(?i)(Property:\\s*\\S*(?:password|secret|token|key)\\S*\\s+Value:[ \\t]*)"
              + "([\\s\\S]*?)(?=\\r?\\n\\s*(?:Origin|Reason):|\\z)");
  private static final Pattern BEARER =
      Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+");
  private static final Pattern JWT =
      Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
  private static final Pattern EMAIL =
      Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
  private static final Pattern CARD =
      Pattern.compile("(?<![\\d-])\\d(?:[ -]?\\d){12,18}(?![\\d-])");
  private static final Pattern INTERNATIONAL_PHONE =
      Pattern.compile("(?<![\\w+])\\+\\d{1,3}(?:[ .-]?\\(?\\d+\\)?){2,6}(?!\\w)");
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
    String masked =
        REJECTED_SETTING.matcher(text).replaceAll("$1" + Matcher.quoteReplacement(REPLACEMENT));
    masked =
        SECRET_ASSIGNMENT
            .matcher(masked)
            .replaceAll("$1$2" + Matcher.quoteReplacement(REPLACEMENT));
    masked = BEARER.matcher(masked).replaceAll("$1 " + Matcher.quoteReplacement(REPLACEMENT));
    masked = JWT.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    masked = EMAIL.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    masked = maskCards(masked);
    masked = INTERNATIONAL_PHONE.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
    return NORTH_AMERICAN_PHONE.matcher(masked).replaceAll(Matcher.quoteReplacement(REPLACEMENT));
  }

  /**
   * Masks digit runs that pass the Luhn check and leaves other long numbers, like ids, alone.
   *
   * @param text the text to scan
   * @return the text with card numbers masked
   */
  private static String maskCards(String text) {
    Matcher matcher = CARD.matcher(text);
    StringBuilder result = new StringBuilder(text.length());
    while (matcher.find()) {
      String replacement = passesLuhn(matcher.group()) ? REPLACEMENT : matcher.group();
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
      if (c < '0' || c > '9') {
        continue;
      }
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
    return sum % 10 == 0;
  }
}

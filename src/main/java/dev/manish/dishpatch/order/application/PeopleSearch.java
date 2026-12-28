package dev.manish.dishpatch.order.application;

import java.util.Locale;

/**
 * What someone typed to find a person, as {@code LIKE} patterns with its wildcards as themselves.
 * The customer list and the order list search by the same rules.
 *
 * @param pattern finds the text anywhere in a lower-case name
 * @param emailPattern finds an email
 * @param phonePattern finds a phone number; empty, which finds none, when too few digits were typed
 */
record PeopleSearch(String pattern, String emailPattern, String phonePattern) {

  /** Fewer digits than this in a search are not looked for in phone numbers. */
  private static final int MIN_PHONE_DIGITS = 3;

  /** The digits of a phone number without its country code; no fewer count as a whole number. */
  private static final int WHOLE_PHONE_DIGITS = 10;

  /**
   * Reads what was typed.
   *
   * @param typed the text; empty finds everyone
   * @param anyPart whether a part of an email or phone number finds it. Not for those who see them
   *     masked: repeated searches for a part would spell out what the mask hides (KAN-276)
   * @return the patterns
   */
  static PeopleSearch of(String typed, boolean anyPart) {
    String text = typed.strip().toLowerCase(Locale.ROOT);
    boolean loose = anyPart || text.isEmpty();
    return new PeopleSearch(
        containing(text),
        loose ? containing(text) : escaped(text),
        phonePattern(text.replaceAll("\\D", ""), loose));
  }

  private static String phonePattern(String digits, boolean anyPart) {
    if (anyPart) {
      return digits.length() < MIN_PHONE_DIGITS ? "" : containing(digits);
    }
    // The end of the number, so that it is found without its country code.
    return digits.length() < WHOLE_PHONE_DIGITS ? "" : "%%%s".formatted(digits);
  }

  private static String containing(String text) {
    return "%%%s%%".formatted(escaped(text));
  }

  private static String escaped(String text) {
    return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
}

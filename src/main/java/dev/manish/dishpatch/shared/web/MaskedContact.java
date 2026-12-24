package dev.manish.dishpatch.shared.web;

/**
 * Contact details with most of them hidden, for callers who may see a person but not how to reach
 * them (KAN-262, KAN-318).
 */
public final class MaskedContact {

  private static final String HIDDEN = "***";
  private static final int SHOWN_DIGITS = 4;

  private MaskedContact() {}

  /**
   * An email with its local part hidden, such as {@code a***@example.com}.
   *
   * @param email the full address
   * @return the masked address
   */
  public static String email(String email) {
    int at = email.indexOf('@');
    return at <= 0 ? HIDDEN : "%c***%s".formatted(email.charAt(0), email.substring(at));
  }

  /**
   * A phone number with all but its last four digits hidden, such as {@code ***0123}.
   *
   * @param phone the full number
   * @return the masked number
   */
  public static String phone(String phone) {
    return phone.length() <= SHOWN_DIGITS
        ? HIDDEN
        : HIDDEN.concat(phone.substring(phone.length() - SHOWN_DIGITS));
  }
}

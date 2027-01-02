package dev.manish.dishpatch.marketing.domain;

/** The emails a restaurant can send by itself, in the order a day's guests are picked. */
public enum EmailKind {

  /** A treat around a guest's birthday (KAN-517). */
  BIRTHDAY(
      "A birthday treat from %s",
      "Happy birthday! Come and celebrate with us. Here is a treat for you."),

  /** The day after a guest's first order (KAN-518). */
  WELCOME(
      "Thank you for your first order at %s",
      "Thank you for ordering with us. We hope you liked it, and we'd love to cook for you again."),

  /** After every few orders (KAN-518). */
  THANK_YOU("Thank you from %s", "You keep coming back, and that means a lot to us. Thank you."),

  /** To a guest who hasn't ordered for a while (KAN-516). */
  WIN_BACK(
      "We miss you at %s",
      "It has been a while since your last order. Here is something for the next one.");

  private final String subject;
  private final String message;

  EmailKind(String subject, String message) {
    this.subject = subject;
    this.message = message;
  }

  /**
   * The subject until the owner writes one.
   *
   * @param restaurant the restaurant's name
   * @return the subject line
   */
  public String subject(String restaurant) {
    return subject.formatted(restaurant);
  }

  /**
   * The words until the owner writes some.
   *
   * @return the message
   */
  public String message() {
    return message;
  }

  /**
   * The offer and the days until the owner chooses.
   *
   * @return the terms
   */
  public EmailTerms terms() {
    return switch (this) {
      case BIRTHDAY -> new EmailTerms(EmailOffer.freeDish(null), null, 14, 7);
      case WELCOME -> new EmailTerms(EmailOffer.NONE, null, 30, 1);
      case THANK_YOU -> new EmailTerms(EmailOffer.NONE, null, 30, 5);
      case WIN_BACK -> new EmailTerms(EmailOffer.percentOff("10"), null, 14, 30);
    };
  }

  /**
   * Whether the email says nothing without an offer.
   *
   * @return true for a win-back and a birthday
   */
  public boolean needsOffer() {
    return this == WIN_BACK || this == BIRTHDAY;
  }

  /**
   * Whether a number of days or orders makes sense for this email.
   *
   * @param count days without an order, days before the birthday or every how many orders
   * @return true when it does
   */
  boolean accepts(int count) {
    return switch (this) {
      case WIN_BACK -> count == 30 || count == 45 || count == 60 || count == 90;
      case BIRTHDAY -> count >= 1 && count <= 30;
      case THANK_YOU -> count >= 2 && count <= 50;
      case WELCOME -> count == 1;
    };
  }
}

package dev.manish.dishpatch.payment.domain;

/** Why a reported payment does not match its order (KAN-112). */
public enum PaymentMismatch {
  /** The payment's metadata names another order. */
  ORDER("it names another order"),

  /** The payment's metadata names another restaurant. */
  TENANT("it names another restaurant"),

  /** The payment's metadata names another location. */
  LOCATION("it names another location"),

  /** The amount paid differs from the order's total. */
  AMOUNT("the amount paid differs from the order total"),

  /** The currency paid differs from the order's currency. */
  CURRENCY("the currency paid differs from the order currency");

  private final String description;

  PaymentMismatch(String description) {
    this.description = description;
  }

  /**
   * The mismatch in words for staff.
   *
   * @return such as {@code the amount paid differs from the order total}
   */
  public String description() {
    return description;
  }
}

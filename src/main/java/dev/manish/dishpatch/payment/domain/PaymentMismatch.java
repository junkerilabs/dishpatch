package dev.manish.dishpatch.payment.domain;

import java.util.List;
import java.util.stream.Collectors;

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

  /**
   * Mismatches as one sentence for staff.
   *
   * @param mismatches what does not match; not empty
   * @return such as {@code The payment does not match its order: the amount paid differs from the
   *     order total.}
   */
  public static String describe(List<PaymentMismatch> mismatches) {
    if (mismatches.isEmpty()) {
      throw new IllegalArgumentException("Nothing to describe");
    }
    return "The payment does not match its order: %s."
        .formatted(
            mismatches.stream()
                .map(PaymentMismatch::description)
                .collect(Collectors.joining(", ")));
  }
}

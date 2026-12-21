package dev.manish.dishpatch.payment.domain;

import java.util.Locale;

/** Where a payment attempt stands, named as Stripe names a PaymentIntent's status. */
public enum PaymentStatus {
  REQUIRES_PAYMENT_METHOD,
  REQUIRES_CONFIRMATION,
  REQUIRES_ACTION,
  PROCESSING,
  REQUIRES_CAPTURE,
  CANCELED,
  SUCCEEDED;

  /**
   * Reads Stripe's lower-case status.
   *
   * @param stripeStatus such as {@code requires_payment_method}
   * @return the status
   * @throws IllegalArgumentException for a status Stripe does not document
   */
  public static PaymentStatus fromStripe(String stripeStatus) {
    return valueOf(stripeStatus.toUpperCase(Locale.ROOT));
  }
}

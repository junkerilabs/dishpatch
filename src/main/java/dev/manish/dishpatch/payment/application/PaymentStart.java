package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * What the checkout page needs to collect a card payment with Stripe.js.
 *
 * @param paymentId the payment attempt
 * @param clientSecret the secret the browser confirms the payment with
 * @param publishableKey the platform's Stripe.js key
 * @param stripeAccount the location's connected account, which Stripe.js starts for
 * @param status where the payment stands
 * @param amount the order's total, which the payment collects
 */
public record PaymentStart(
    UUID paymentId,
    String clientSecret,
    String publishableKey,
    String stripeAccount,
    PaymentStatus status,
    Money amount) {

  /** Leaves the client secret out of logs. */
  @Override
  public String toString() {
    return "PaymentStart[paymentId=%s, status=%s]".formatted(paymentId, status);
  }
}

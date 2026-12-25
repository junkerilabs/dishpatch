package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.PaymentStart;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * What the checkout page needs to collect the card payment with Stripe.js.
 *
 * @param paymentId the payment attempt
 * @param clientSecret the secret the browser passes to Stripe.js to confirm the payment
 * @param publishableKey the platform's Stripe.js key
 * @param stripeAccount the restaurant's connected account; Stripe.js starts with {@code
 *     Stripe(publishableKey, {stripeAccount})}
 * @param status where the payment stands, as Stripe names it
 * @param amount the order's total
 * @param currency the total's currency
 */
public record PaymentResponse(
    UUID paymentId,
    String clientSecret,
    @Schema(description = "The platform's Stripe.js key") String publishableKey,
    @Schema(
            description =
                "The restaurant's connected account, passed to Stripe.js as stripeAccount")
        String stripeAccount,
    PaymentStatus status,
    BigDecimal amount,
    String currency) {

  static PaymentResponse of(PaymentStart start) {
    return new PaymentResponse(
        start.paymentId(),
        start.clientSecret(),
        start.publishableKey(),
        start.stripeAccount(),
        start.status(),
        start.amount().amount(),
        start.amount().currency().getCurrencyCode());
  }

  /** Leaves the client secret out of logs. */
  @Override
  public String toString() {
    return "PaymentResponse[paymentId=%s, status=%s]".formatted(paymentId, status);
  }
}

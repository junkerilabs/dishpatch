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
 * @param publishableKey the location's Stripe.js key
 * @param status where the payment stands, as Stripe names it
 * @param amount the order's total
 * @param currency the total's currency
 */
public record PaymentResponse(
    UUID paymentId,
    String clientSecret,
    @Schema(description = "The location's Stripe.js key; empty when the location saved none")
        String publishableKey,
    PaymentStatus status,
    @Schema(type = "string", example = "24.50") BigDecimal amount,
    String currency) {

  static PaymentResponse of(PaymentStart start) {
    return new PaymentResponse(
        start.paymentId(),
        start.clientSecret(),
        start.publishableKey(),
        start.status(),
        start.amount().amount(),
        start.amount().currency().getCurrencyCode());
  }

  /** Leaves the client secret out of logs. */
  @Override
  public String toString() {
    return "PaymentResponse[paymentId=" + paymentId + ", status=" + status + "]";
  }
}

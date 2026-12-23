package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;

/**
 * A dispute as Stripe reports it in a {@code charge.dispute.*} event (KAN-223).
 *
 * @param disputeId Stripe's id for the dispute, such as {@code dp_123}
 * @param paymentIntentId the disputed PaymentIntent
 * @param chargeId the disputed charge
 * @param amountMinor the disputed amount in the currency's smallest unit
 * @param currency the currency
 * @param reason Stripe's reason code, such as {@code fraudulent}
 * @param status where the dispute stands
 * @param evidenceDueBy when the restaurant's evidence is due, if Stripe says
 */
public record ReportedDispute(
    String disputeId,
    String paymentIntentId,
    String chargeId,
    long amountMinor,
    Currency currency,
    String reason,
    DisputeStatus status,
    Optional<Instant> evidenceDueBy) {

  /** Checks the values are present. */
  public ReportedDispute {
    Objects.requireNonNull(disputeId, "disputeId");
    Objects.requireNonNull(paymentIntentId, "paymentIntentId");
    Objects.requireNonNull(chargeId, "chargeId");
    Objects.requireNonNull(currency, "currency");
    Objects.requireNonNull(reason, "reason");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(evidenceDueBy, "evidenceDueBy");
    if (amountMinor < 0) {
      throw new IllegalArgumentException("A disputed amount is never negative");
    }
  }

  /**
   * The disputed amount.
   *
   * @return the amount
   */
  public Money amount() {
    return new Money(
        BigDecimal.valueOf(amountMinor, currency.getDefaultFractionDigits()), currency);
  }
}

package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What the payment provider says about a refund (KAN-118), from its answer to the send or from a
 * webhook.
 *
 * @param refundId our refund's id from the provider refund's metadata, empty for a refund made
 *     outside this application
 * @param externalId the provider's id, such as {@code re_123}
 * @param status where the provider says it stands
 * @param failureReason the provider's reason when it failed, or empty
 * @param charged what the refund gave back and from which payment, when the report carries it; a
 *     refund made in the Stripe Dashboard is recorded from it (KAN-224)
 */
public record ReportedRefund(
    Optional<UUID> refundId,
    String externalId,
    RefundStatus status,
    Optional<String> failureReason,
    Optional<Charged> charged) {

  /** Checks the values are present. */
  public ReportedRefund {
    Objects.requireNonNull(refundId, "refundId");
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(failureReason, "failureReason");
    Objects.requireNonNull(charged, "charged");
  }

  /**
   * A report that does not say what was given back, such as the provider's answer to a send.
   *
   * @param refundId our refund's id, empty for a refund made outside this application
   * @param externalId the provider's id
   * @param status where it stands
   * @param failureReason the provider's reason when it failed, or empty
   */
  public ReportedRefund(
      Optional<UUID> refundId,
      String externalId,
      RefundStatus status,
      Optional<String> failureReason) {
    this(refundId, externalId, status, failureReason, Optional.empty());
  }

  /**
   * What a refund gave back and from which payment.
   *
   * @param paymentIntentId the PaymentIntent the money came from
   * @param chargeId the charge the money came from
   * @param amount what went back
   */
  public record Charged(String paymentIntentId, String chargeId, Money amount) {

    /** Checks the values are present. */
    public Charged {
      Objects.requireNonNull(paymentIntentId, "paymentIntentId");
      Objects.requireNonNull(chargeId, "chargeId");
      Objects.requireNonNull(amount, "amount");
    }
  }
}

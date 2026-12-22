package dev.manish.dishpatch.payment.domain;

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
 */
public record ReportedRefund(
    Optional<UUID> refundId,
    String externalId,
    RefundStatus status,
    Optional<String> failureReason) {

  /** Checks the values are present. */
  public ReportedRefund {
    Objects.requireNonNull(refundId, "refundId");
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(failureReason, "failureReason");
  }
}

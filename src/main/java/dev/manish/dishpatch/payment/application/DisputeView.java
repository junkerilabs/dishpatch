package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.Dispute;
import dev.manish.dishpatch.payment.domain.DisputeOutcome;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A dispute as staff see it on its order (KAN-223).
 *
 * @param id the dispute
 * @param externalId the provider's id
 * @param amount the disputed amount
 * @param reason the provider's reason code
 * @param status where it stands
 * @param evidenceDueBy when the evidence is due, if the provider said
 * @param outcome how it ended, once it did
 * @param closedAt when it ended
 * @param feeReturned what Dishpatch returned of its fee
 * @param openedAt when Dishpatch first heard of it
 */
public record DisputeView(
    UUID id,
    String externalId,
    Money amount,
    String reason,
    DisputeStatus status,
    Optional<Instant> evidenceDueBy,
    Optional<DisputeOutcome> outcome,
    Optional<Instant> closedAt,
    Money feeReturned,
    Instant openedAt) {

  static DisputeView of(Dispute dispute) {
    return new DisputeView(
        dispute.getId(),
        dispute.getExternalId(),
        dispute.getAmount(),
        dispute.getReason(),
        dispute.getStatus(),
        dispute.getEvidenceDueBy(),
        dispute.getOutcome(),
        dispute.getClosedAt(),
        dispute.getFeeReturned(),
        dispute.getCreatedAt());
  }
}

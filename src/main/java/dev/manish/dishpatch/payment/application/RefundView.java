package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundSource;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A refund as staff see it, and as a replayed request answers.
 *
 * @param id the refund
 * @param orderId the order
 * @param kind a full, amount or item refund
 * @param status where it stands
 * @param amount what goes back
 * @param currency the amount's currency
 * @param paidBackInFull whether the customer then has everything back
 * @param units the units per order line, for an item refund
 * @param reason why
 * @param requestedBy who asked, or {@code null} for a refund made in the Stripe Dashboard
 * @param requestedByOperator the platform operator who asked from inside the restaurant, or {@code
 *     null}
 * @param source where the refund was made
 * @param requestedAt when
 * @param failureReason why the provider refused it, or {@code null}
 * @param deviceId the till that gave cash back, or {@code null} for a card refund
 * @param drawerSessionId the drawer session the cash came out of, or {@code null}
 */
public record RefundView(
    UUID id,
    UUID orderId,
    RefundKind kind,
    RefundStatus status,
    BigDecimal amount,
    String currency,
    boolean paidBackInFull,
    Map<UUID, Integer> units,
    String reason,
    UUID requestedBy,
    UUID requestedByOperator,
    RefundSource source,
    Instant requestedAt,
    String failureReason,
    UUID deviceId,
    UUID drawerSessionId) {

  static RefundView of(Refund refund) {
    return new RefundView(
        refund.getId(),
        refund.getOrderId(),
        refund.getKind(),
        refund.getStatus(),
        refund.getAmount().amount(),
        refund.getAmount().currency().getCurrencyCode(),
        refund.isPaidBackInFull(),
        refund.getUnits(),
        refund.getReason(),
        refund.getRequestedBy().orElse(null),
        refund.getRequestedByOperator().orElse(null),
        refund.getSource(),
        refund.getCreatedAt(),
        refund.getFailureReason().orElse(null),
        refund.getDeviceId().orElse(null),
        refund.getDrawerSessionId().orElse(null));
  }
}

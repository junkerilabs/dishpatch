package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.RefundView;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundSource;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A refund.
 *
 * @param id the refund
 * @param kind a full, amount or item refund
 * @param status where it stands
 * @param amount what goes back
 * @param currency the amount's currency
 * @param paidBackInFull whether the customer then has everything back, fees and tip included
 * @param items the units per order line, for an item refund
 * @param reason why
 * @param requestedBy who asked, absent for a refund made in the Stripe Dashboard
 * @param requestedByOperator the platform operator who asked, when one did instead
 * @param source where the refund was made: in Dishpatch or in the Stripe Dashboard
 * @param requestedAt when
 * @param failureReason why the provider refused it, when it did
 * @param deviceId the paired till it was given back at; absent for a refund through Stripe
 * @param drawerSessionId the drawer session the cash came out of; absent for any card
 */
public record RefundResponse(
    UUID id,
    RefundKind kind,
    RefundStatus status,
    BigDecimal amount,
    String currency,
    boolean paidBackInFull,
    List<RefundBody.Item> items,
    String reason,
    UUID requestedBy,
    @Schema(description = "The platform operator who asked, when one did from inside the tenant")
        UUID requestedByOperator,
    RefundSource source,
    Instant requestedAt,
    String failureReason,
    @Schema(
            description =
                "The paired till it was given back at; absent for a refund through Stripe")
        UUID deviceId,
    @Schema(description = "The drawer session the cash came out of; absent for any card")
        UUID drawerSessionId) {

  static RefundResponse of(RefundView refund) {
    return new RefundResponse(
        refund.id(),
        refund.kind(),
        refund.status(),
        refund.amount(),
        refund.currency(),
        refund.paidBackInFull(),
        refund.units().entrySet().stream()
            .map(entry -> new RefundBody.Item(entry.getKey(), entry.getValue()))
            .toList(),
        refund.reason(),
        refund.requestedBy(),
        refund.requestedByOperator(),
        refund.source(),
        refund.requestedAt(),
        refund.failureReason(),
        refund.deviceId(),
        refund.drawerSessionId());
  }
}

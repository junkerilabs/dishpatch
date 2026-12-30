package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * A staff member moving an order to another status (KAN-296).
 *
 * @param status the status asked for
 * @param reason why, such as a cancellation reason; optional
 * @param approvalId a manager's approval, for a cancellation that staff may not make alone;
 *     optional
 */
public record OrderStatusRequest(
    @Schema(description = "The status asked for") @NotNull OrderStatus status,
    @Schema(description = "Why, such as a cancellation reason; kept in the order's history")
        @Size(max = 500) String reason,
    @Schema(
            description =
                "A manager's approval from the till, for cancelling an order that was paid by card"
                    + " or taken at a till")
        UUID approvalId) {

  /**
   * Whether this cancels the order, the only change a billing operator may make (KAN-350).
   *
   * @return true for a cancellation
   */
  public boolean cancels() {
    return status == OrderStatus.CANCELLED;
  }

  /** The reason, or blank for none. */
  String reasonOrBlank() {
    return reason == null ? "" : reason;
  }
}

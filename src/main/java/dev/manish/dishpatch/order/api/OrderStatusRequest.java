package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A staff member moving an order to another status (KAN-296).
 *
 * @param status the status asked for
 * @param reason why, such as a cancellation reason; optional
 */
public record OrderStatusRequest(
    @Schema(description = "The status asked for") @NotNull OrderStatus status,
    @Schema(description = "Why, such as a cancellation reason; kept in the order's history")
        @Size(max = 500) String reason) {

  /** The reason, or blank for none. */
  String reasonOrBlank() {
    return reason == null ? "" : reason;
  }
}

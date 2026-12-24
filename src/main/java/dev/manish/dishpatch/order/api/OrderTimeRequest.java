package dev.manish.dishpatch.order.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

/**
 * A staff member moving an order to another time (KAN-301).
 *
 * @param requestedTime the new time
 */
public record OrderTimeRequest(
    @Schema(description = "One of the location's order times") @NotNull Instant requestedTime) {}

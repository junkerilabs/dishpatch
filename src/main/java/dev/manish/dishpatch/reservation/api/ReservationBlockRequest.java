package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.shared.validation.PlainText;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;

/**
 * Time to take no reservations for, in the location's own time. A whole date runs from its midnight
 * to the next one.
 *
 * @param from the first time blocked
 * @param to the first time bookable again
 * @param reason why, for staff only; may be left out
 */
record ReservationBlockRequest(
    @NotNull @Schema(type = "string", example = "2027-01-01T00:00:00") LocalDateTime from,
    @NotNull @Schema(type = "string", example = "2027-01-02T00:00:00") LocalDateTime to,
    @Size(max = 200) @Pattern(regexp = PlainText.ONE_LINE) String reason) {}

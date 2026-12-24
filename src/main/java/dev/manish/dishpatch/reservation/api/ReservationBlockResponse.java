package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.ReservationSettingsService.BlockedTime;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Time a location takes no reservations for.
 *
 * @param id the block
 * @param from the first local time blocked
 * @param to the first local time bookable again
 * @param timeZone the IANA zone the times are in
 * @param reason why, or absent
 */
record ReservationBlockResponse(
    UUID id,
    @Schema(type = "string", example = "2027-01-01T00:00:00") LocalDateTime from,
    @Schema(type = "string", example = "2027-01-02T00:00:00") LocalDateTime to,
    String timeZone,
    String reason) {

  static ReservationBlockResponse of(BlockedTime block) {
    return new ReservationBlockResponse(
        block.id(), block.from(), block.to(), block.zone().getId(), block.reason().orElse(null));
  }
}

package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.StaffReservations.Wanted;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;

/**
 * A booking's new time and party size.
 *
 * @param time when the party comes, on the location's clock
 * @param partySize how many guests are coming
 * @param allowOverLimit true to go over the guest limit after the warning
 */
record ChangeReservationRequest(
    @NotNull @Schema(type = "string", example = "2027-03-12T18:30:00") LocalDateTime time,
    @NotNull @Min(1) @Max(1000) Integer partySize,
    Boolean allowOverLimit) {

  Wanted wanted() {
    return new Wanted(time, partySize, Boolean.TRUE.equals(allowOverLimit));
  }
}

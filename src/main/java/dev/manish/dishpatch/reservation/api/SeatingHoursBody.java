package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.domain.SeatingHours;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.time.DayOfWeek;
import java.time.LocalTime;

/**
 * When booked parties are seated on one day, in the location's own time. A last seating earlier
 * than the first runs past midnight.
 *
 * @param day the day of the first seating
 * @param firstSeatingAt the earliest time a party may book
 * @param lastSeatingAt the latest time a party may book, itself included
 */
@Schema(name = "SeatingHours")
record SeatingHoursBody(
    @NotNull DayOfWeek day,
    @NotNull @Schema(type = "string", example = "17:00:00") LocalTime firstSeatingAt,
    @NotNull @Schema(type = "string", example = "21:30:00") LocalTime lastSeatingAt) {

  static SeatingHoursBody of(SeatingHours hours) {
    return new SeatingHoursBody(hours.day(), hours.firstSeatingAt(), hours.lastSeatingAt());
  }

  SeatingHours toHours() {
    return new SeatingHours(day, firstSeatingAt, lastSeatingAt);
  }
}

package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.GuestReservations.Times;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * The times a party can book on a date.
 *
 * @param date the date asked for
 * @param partySize the party asked for
 * @param timeZone the location's IANA zone
 * @param times the times in order; empty when nothing is left
 */
record ReservationTimesResponse(
    LocalDate date, int partySize, String timeZone, List<OpenTime> times) {

  static ReservationTimesResponse of(LocalDate date, int partySize, Times found) {
    return new ReservationTimesResponse(
        date,
        partySize,
        found.zone().getId(),
        found.startsAt().stream()
            .map(time -> new OpenTime(time, LocalTime.ofInstant(time, found.zone())))
            .toList());
  }

  /**
   * One bookable time.
   *
   * @param startsAt the moment, to send back when booking
   * @param localTime the time on the location's clock, to show
   */
  @Schema(name = "OpenReservationTime")
  record OpenTime(
      Instant startsAt, @Schema(type = "string", example = "18:30:00") LocalTime localTime) {}
}

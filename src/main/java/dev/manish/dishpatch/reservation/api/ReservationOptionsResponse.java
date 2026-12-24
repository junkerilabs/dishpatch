package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.GuestReservations.Options;
import java.time.LocalDate;

/**
 * What a location books online, for the booking form.
 *
 * @param enabled whether it takes online reservations
 * @param minPartySize the smallest party it books online
 * @param maxPartySize the largest party it books online; larger ones contact the restaurant
 * @param firstDate today at the location
 * @param lastDate the last date that can be booked
 * @param timeZone the location's IANA zone
 */
record ReservationOptionsResponse(
    boolean enabled,
    int minPartySize,
    int maxPartySize,
    LocalDate firstDate,
    LocalDate lastDate,
    String timeZone) {

  static ReservationOptionsResponse of(Options options) {
    return new ReservationOptionsResponse(
        options.rules().enabled(),
        options.rules().minPartySize(),
        options.rules().maxPartySize(),
        options.firstDate(),
        options.lastDate(),
        options.zone().getId());
  }
}

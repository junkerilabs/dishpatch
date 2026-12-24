package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.ReservationSettingsService.Versioned;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import java.util.List;

/**
 * When a location takes reservations and what it accepts.
 *
 * @param enabled whether guests may book
 * @param hours when booked parties are seated, Monday first
 * @param timeZone the IANA zone the hours are in
 * @param slotMinutes the gap between bookable times
 * @param stayMinutes how long a party usually stays
 * @param minPartySize the smallest party that may book
 * @param maxPartySize the largest party that may book
 * @param guestLimit the most guests booked at the same time; 0 until it is set
 * @param minNoticeMinutes how long before its time a booking must be made
 * @param maxDaysAhead how many days ahead guests may book
 * @param bookingEmails whether the location is emailed when a guest books or cancels online
 */
record ReservationSettingsResponse(
    boolean enabled,
    List<SeatingHoursBody> hours,
    String timeZone,
    int slotMinutes,
    int stayMinutes,
    int minPartySize,
    int maxPartySize,
    int guestLimit,
    int minNoticeMinutes,
    int maxDaysAhead,
    boolean bookingEmails) {

  static ReservationSettingsResponse of(Versioned settings) {
    BookingRules rules = settings.rules();
    return new ReservationSettingsResponse(
        rules.enabled(),
        settings.hours().stream().map(SeatingHoursBody::of).toList(),
        settings.zone().getId(),
        rules.slotMinutes(),
        rules.stayMinutes(),
        rules.minPartySize(),
        rules.maxPartySize(),
        rules.guestLimit(),
        rules.minNoticeMinutes(),
        rules.maxDaysAhead(),
        settings.bookingEmails());
  }
}

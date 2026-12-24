package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.application.StaffReservations.Entry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A reservation as staff see it.
 *
 * @param id the reservation
 * @param status where it stands
 * @param startsAt when the party is seated
 * @param time the same time on the location's clock
 * @param timeZone the location's IANA zone
 * @param partySize how many guests are coming
 * @param name the guest's name
 * @param phone the guest's phone
 * @param email the guest's email; absent when a phone booking gave none
 * @param note what the restaurant should know; empty when nothing
 */
record StaffReservationResponse(
    UUID id,
    ReservationStatus status,
    Instant startsAt,
    @Schema(type = "string", example = "2027-03-12T18:30:00") LocalDateTime time,
    String timeZone,
    int partySize,
    String name,
    String phone,
    String email,
    String note) {

  static StaffReservationResponse of(Entry entry) {
    ReservationView reservation = entry.reservation();
    ReservationView.Guest guest = reservation.guest();
    return new StaffReservationResponse(
        reservation.id(),
        reservation.status(),
        reservation.startsAt(),
        LocalDateTime.ofInstant(reservation.startsAt(), entry.zone()),
        entry.zone().getId(),
        reservation.partySize(),
        guest.name(),
        guest.phone(),
        guest.email().orElse(null),
        guest.note());
  }
}

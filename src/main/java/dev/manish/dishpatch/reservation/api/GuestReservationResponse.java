package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.application.GuestReservations.Detail;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

/**
 * A booking as its guest sees it.
 *
 * @param id the reservation
 * @param locationId the location
 * @param locationName the restaurant's name; absent once the location is archived
 * @param locationPhone the restaurant's phone number; absent once the location is archived
 * @param timeZone the location's IANA zone, for showing the time; absent once it is archived
 * @param status where the booking stands
 * @param partySize how many guests are coming
 * @param startsAt when the party is seated
 * @param name the guest's name
 * @param email the guest's email; absent when a phone booking gave none
 * @param phone the guest's phone
 * @param note what the guest told the restaurant; empty when nothing
 * @param cancellable whether the guest may still cancel online
 */
record GuestReservationResponse(
    UUID id,
    UUID locationId,
    String locationName,
    String locationPhone,
    String timeZone,
    ReservationStatus status,
    int partySize,
    Instant startsAt,
    String name,
    String email,
    String phone,
    String note,
    boolean cancellable) {

  static GuestReservationResponse of(Detail detail) {
    ReservationView reservation = detail.reservation();
    ReservationView.Guest guest = reservation.guest();
    return new GuestReservationResponse(
        reservation.id(),
        reservation.locationId(),
        detail.locationName().orElse(null),
        detail.locationPhone().orElse(null),
        detail.zone().map(ZoneId::getId).orElse(null),
        reservation.status(),
        reservation.partySize(),
        reservation.startsAt(),
        guest.name(),
        guest.email().orElse(null),
        guest.phone(),
        guest.note(),
        detail.cancellable());
  }
}

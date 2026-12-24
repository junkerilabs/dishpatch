package dev.manish.dishpatch.reservation.api;

/**
 * A new booking.
 *
 * @param reservation the booking
 * @param linkToken opens the booking later without an account, like the link in the email
 */
record BookedReservationResponse(GuestReservationResponse reservation, String linkToken) {}

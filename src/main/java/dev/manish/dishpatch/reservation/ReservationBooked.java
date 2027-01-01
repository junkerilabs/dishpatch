package dev.manish.dishpatch.reservation;

import java.util.UUID;

/**
 * Published inside the transaction that wrote a new booking. Listeners that send emails schedule
 * their work as tasks in the same transaction (ADR 0013), so a rolled-back booking triggers
 * nothing. Read the booking with {@link Reservations}.
 *
 * @param reservationId the reservation
 * @param tellLocation whether the location wants an email about it: a guest booked online, and the
 *     location did not turn these emails off
 * @param byGuest whether a guest booked online, and not staff for them
 */
public record ReservationBooked(UUID reservationId, boolean tellLocation, boolean byGuest) {}

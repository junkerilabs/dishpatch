package dev.manish.dishpatch.reservation;

import java.util.UUID;

/**
 * Published inside the transaction that wrote a new booking. Listeners that send emails schedule
 * their work as tasks in the same transaction (ADR 0013), so a rolled-back booking triggers
 * nothing. Read the booking with {@link Reservations}.
 *
 * @param reservationId the reservation
 */
public record ReservationBooked(UUID reservationId) {}

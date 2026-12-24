package dev.manish.dishpatch.reservation;

import java.util.UUID;

/**
 * Published inside the transaction that cancelled a booking, as {@link ReservationBooked} is.
 *
 * @param reservationId the reservation, which reads as cancelled
 * @param tellGuest whether the guest has yet to hear of it: staff cancelled it
 * @param tellLocation whether the location wants an email about it: the guest cancelled it, and the
 *     location did not turn these emails off
 */
public record ReservationCancelled(UUID reservationId, boolean tellGuest, boolean tellLocation) {}

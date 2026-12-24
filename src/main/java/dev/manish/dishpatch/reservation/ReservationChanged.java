package dev.manish.dishpatch.reservation;

import java.util.UUID;

/**
 * Published inside the transaction in which staff changed a booking's time or party size, as {@link
 * ReservationBooked} is.
 *
 * @param reservationId the reservation, which reads as changed
 */
public record ReservationChanged(UUID reservationId) {}

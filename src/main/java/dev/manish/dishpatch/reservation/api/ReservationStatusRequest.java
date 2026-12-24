package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.ReservationStatus;
import jakarta.validation.constraints.NotNull;

/**
 * Staff moving a reservation to another status.
 *
 * @param status the status asked for
 * @param allowOverLimit true to go over the guest limit after the warning, when a party that lost
 *     its seats takes them back
 */
record ReservationStatusRequest(@NotNull ReservationStatus status, Boolean allowOverLimit) {}

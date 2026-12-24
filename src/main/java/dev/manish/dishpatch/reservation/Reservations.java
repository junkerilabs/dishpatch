package dev.manish.dishpatch.reservation;

import java.util.Optional;
import java.util.UUID;

/** What other modules may ask about reservations, in the current tenant. */
public interface Reservations {

  /**
   * One reservation.
   *
   * @param reservationId the reservation
   * @return the reservation, or empty when the tenant has no such reservation
   */
  Optional<ReservationView> find(UUID reservationId);

  /**
   * A new token for the private link a guest opens their reservation with. Only its hash is kept,
   * and earlier links keep working.
   *
   * @param reservationId a reservation of the current tenant
   * @return the token to put in the link
   */
  String issueLink(UUID reservationId);
}

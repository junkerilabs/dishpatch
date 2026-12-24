package dev.manish.dishpatch.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A reservation as other modules read it, such as the emails about it.
 *
 * @param id the reservation
 * @param locationId the location
 * @param status where it stands
 * @param partySize how many guests are coming
 * @param startsAt when the party is seated
 * @param guest who booked
 */
public record ReservationView(
    UUID id,
    UUID locationId,
    ReservationStatus status,
    int partySize,
    Instant startsAt,
    Guest guest) {

  /**
   * Who booked, and what they told the restaurant.
   *
   * @param name the guest's name
   * @param email the guest's email, or empty when a phone booking gave none
   * @param phone the guest's phone, in E.164 form
   * @param note what they told the restaurant; empty when nothing
   */
  public record Guest(String name, Optional<String> email, String phone, String note) {

    /** Leaves the contact details out, which are personal data. */
    @Override
    public String toString() {
      return "Guest[]";
    }
  }
}

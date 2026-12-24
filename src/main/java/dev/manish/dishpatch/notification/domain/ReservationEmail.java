package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.reservation.ReservationStatus;

/**
 * An email about a reservation. The names are part of stored task names, so a renamed one loses the
 * emails still waiting to be sent.
 */
public enum ReservationEmail {
  /** Tells the guest their booking is confirmed. */
  BOOKED("Your table at %s is booked", ReservationStatus.BOOKED, false),
  /** Tells the guest the restaurant changed the time or the party size. */
  CHANGED("Your reservation at %s has changed", ReservationStatus.BOOKED, false),
  /** Tells the guest the restaurant cancelled the booking. */
  CANCELLED("Your reservation at %s is cancelled", ReservationStatus.CANCELLED, false),
  /** Reminds the guest the day before. */
  REMINDER("Reminder: your table at %s", ReservationStatus.BOOKED, false),
  /** Tells the restaurant a guest booked online. */
  LOCATION_BOOKED("New reservation at %s", ReservationStatus.BOOKED, true),
  /** Tells the restaurant a guest cancelled. */
  LOCATION_CANCELLED("Reservation cancelled at %s", ReservationStatus.CANCELLED, true);

  private final String subject;
  private final ReservationStatus status;
  private final boolean toLocation;

  ReservationEmail(String subject, ReservationStatus status, boolean toLocation) {
    this.subject = subject;
    this.status = status;
    this.toLocation = toLocation;
  }

  /**
   * The subject line.
   *
   * @param locationName the restaurant's name
   * @return the subject
   */
  public String subject(String locationName) {
    return subject.formatted(locationName);
  }

  /**
   * Whether the email still says something true. One that waited until after the next change is not
   * sent.
   *
   * @param now the reservation's status
   * @return true when the reservation stands where the email says
   */
  public boolean fits(ReservationStatus now) {
    return status == now;
  }

  /**
   * Whether it goes to the restaurant and not to the guest.
   *
   * @return true for the restaurant's own notices
   */
  public boolean isToLocation() {
    return toLocation;
  }
}

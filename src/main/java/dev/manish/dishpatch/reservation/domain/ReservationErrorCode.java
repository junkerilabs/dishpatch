package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** The reservation module's problem codes (CONTRIBUTING, Errors). */
public enum ReservationErrorCode implements ErrorCode {

  /** A block must end after it starts and after now. */
  INVALID_RESERVATION_BLOCK(HttpStatus.UNPROCESSABLE_CONTENT, "Blocked time not accepted"),

  /** The location takes no online reservations. */
  RESERVATIONS_OFF(HttpStatus.UNPROCESSABLE_CONTENT, "No online reservations here"),

  /** The party is smaller or larger than the location books online. */
  PARTY_SIZE_NOT_ACCEPTED(HttpStatus.UNPROCESSABLE_CONTENT, "Party size not booked online"),

  /** The time is not offered, or its last seats were just taken. */
  RESERVATION_TIME_UNAVAILABLE(HttpStatus.CONFLICT, "Time no longer available"),

  /** This email or phone already has as many coming bookings here as one guest may make online. */
  TOO_MANY_OPEN_RESERVATIONS(
      HttpStatus.UNPROCESSABLE_CONTENT, "Too many open reservations for one guest"),

  /** The party's time has come, so only the restaurant can change the booking. */
  RESERVATION_NOT_CANCELLABLE(HttpStatus.CONFLICT, "Too late to cancel online"),

  /** Staff gave a time that is over or more than a year away. */
  INVALID_RESERVATION_TIME(HttpStatus.UNPROCESSABLE_CONTENT, "Reservation time not accepted"),

  /** The booking would seat more guests at once than the location allows; staff may insist. */
  GUEST_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "Over the guest limit"),

  /** A customer can't delete their account while a table is booked for them. */
  CUSTOMER_HAS_COMING_RESERVATION(HttpStatus.CONFLICT, "A booking is coming up"),

  /** The reservation's status does not allow this change. */
  RESERVATION_STATUS_NOT_ALLOWED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Not possible in this reservation's status");

  private final HttpStatus status;
  private final String title;

  ReservationErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  @Override
  public HttpStatus status() {
    return status;
  }

  @Override
  public String title() {
    return title;
  }
}

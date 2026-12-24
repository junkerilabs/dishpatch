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

  /** The party's time has come, so only the restaurant can change the booking. */
  RESERVATION_NOT_CANCELLABLE(HttpStatus.CONFLICT, "Too late to cancel online");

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

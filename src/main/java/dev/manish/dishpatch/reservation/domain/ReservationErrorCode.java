package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** The reservation module's problem codes (CONTRIBUTING, Errors). */
public enum ReservationErrorCode implements ErrorCode {

  /** A block must end after it starts and after now. */
  INVALID_RESERVATION_BLOCK(HttpStatus.UNPROCESSABLE_CONTENT, "Blocked time not accepted");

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

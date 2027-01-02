package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** The time clock's problem codes (CONTRIBUTING, Errors). */
public enum TimeClockErrorCode implements ErrorCode {

  /** Only owners, and managers whom an owner allows it, know what people earn (KAN-513). */
  PAY_NOT_ALLOWED(HttpStatus.FORBIDDEN, "You may not do this with people's pay"),

  /** The person is on the clock, maybe since a moment ago on another till. */
  ALREADY_CLOCKED_IN(HttpStatus.CONFLICT, "Already clocked in"),

  /** The person is not on the clock. */
  NOT_CLOCKED_IN(HttpStatus.CONFLICT, "Not clocked in"),

  /** The person is on a break already. */
  ALREADY_ON_BREAK(HttpStatus.CONFLICT, "Already on a break"),

  /** The person is not on a break. */
  NOT_ON_BREAK(HttpStatus.CONFLICT, "Not on a break"),

  /** A till sent a time that is too long ago to be right. */
  PUNCH_TOO_OLD(HttpStatus.UNPROCESSABLE_CONTENT, "Too long ago"),

  /** Nobody of that id works at the location. */
  NOT_ON_THE_TEAM(HttpStatus.UNPROCESSABLE_CONTENT, "Doesn't work here"),

  /** The times are out of order, in the future or too far apart. */
  TIMES_NOT_ACCEPTED(HttpStatus.UNPROCESSABLE_CONTENT, "Times not accepted"),

  /** A time sheet can't cover these dates. */
  DATES_NOT_ACCEPTED(HttpStatus.BAD_REQUEST, "Dates not accepted"),

  /** The person worked another shift at that time. */
  TIMES_OVERLAP(HttpStatus.CONFLICT, "Overlaps another shift"),

  /** A manager's own times are for another manager or the owner to correct. */
  OWN_TIMES(HttpStatus.FORBIDDEN, "Not your own times"),

  /** The shift was taken off the time sheet. */
  TIME_ENTRY_REMOVED(HttpStatus.CONFLICT, "Shift was removed");

  private final HttpStatus status;
  private final String title;

  TimeClockErrorCode(HttpStatus status, String title) {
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

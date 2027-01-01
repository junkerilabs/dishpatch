package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors of the paid extras (KAN-412). */
public enum ExtraErrorCode implements ErrorCode {

  /** The location does not have the extra a device needs. An operator turns it on. */
  EXTRA_NOT_ON(HttpStatus.CONFLICT, "Not turned on for this location"),

  /** The restaurant's app was switched off. Orders are taken on its website (KAN-427). */
  APP_SWITCHED_OFF(HttpStatus.CONFLICT, "Ordering is on the website"),

  /** An extra's price, dates or note are not allowed, or it is not one of the place named. */
  INVALID_EXTRA(HttpStatus.BAD_REQUEST, "Invalid extra");

  private final HttpStatus status;
  private final String title;

  ExtraErrorCode(HttpStatus status, String title) {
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

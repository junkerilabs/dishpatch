package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Refusals for a worker acting outside their locations (BR-007). They are business refusals for a
 * caller who passed the role check, so they carry their own codes rather than the security filters'
 * ACCESS_DENIED.
 */
public enum LocationScopeErrorCode implements ErrorCode {

  /** A staff member or manager acting at a location that is not theirs. */
  LOCATION_NOT_ASSIGNED(HttpStatus.FORBIDDEN, "Location is not yours"),

  /** A staff member or manager changing what every location shares, which only owners do. */
  OWNERS_ONLY(HttpStatus.FORBIDDEN, "Only owners can do this");

  private final HttpStatus status;
  private final String title;

  /**
   * Pairs a code with the HTTP status and problem title it is reported with.
   *
   * @param status the HTTP status of the error response
   * @param title the short, fixed title of the problem
   */
  LocationScopeErrorCode(HttpStatus status, String title) {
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

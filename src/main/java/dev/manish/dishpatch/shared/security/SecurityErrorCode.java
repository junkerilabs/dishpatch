package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Error codes for requests that the security filters refuse before a handler runs. A refusal by
 * role uses {@link dev.manish.dishpatch.shared.error.PlatformErrorCode#ACCESS_DENIED}.
 */
public enum SecurityErrorCode implements ErrorCode {

  /** The request has no access token, or its token is expired, tampered with or for another API. */
  UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Authentication required"),

  /** The caller sent more requests to a rate-limited endpoint than its policy allows. */
  RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many requests");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  SecurityErrorCode(HttpStatus status, String title) {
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

package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Error codes for requests that the security filters and interceptors refuse before a handler runs.
 * A refusal by role uses {@link dev.manish.dishpatch.shared.error.PlatformErrorCode#ACCESS_DENIED}.
 */
public enum SecurityErrorCode implements ErrorCode {

  /** The request has no access token, or its token is expired, tampered with or for another API. */
  UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Authentication required"),

  /**
   * A sensitive platform action needs an authenticator code entered within the last few minutes;
   * the operator enters one at the step-up endpoint and retries (KAN-242).
   */
  STEP_UP_REQUIRED(HttpStatus.FORBIDDEN, "Fresh authenticator code required"),

  /**
   * The caller has not confirmed their email address yet, which ordering, saved addresses and
   * loyalty need (KAN-241); they confirm it with the link they were sent and sign in again.
   */
  EMAIL_NOT_VERIFIED(HttpStatus.FORBIDDEN, "Email not verified"),

  /**
   * An operator working inside a restaurant must say why they refund, cancel or delete (KAN-350),
   * in the {@value OperatorAccessAudit#REASON_HEADER} header.
   */
  OPERATOR_REASON_REQUIRED(HttpStatus.BAD_REQUEST, "Reason required"),

  /** The caller sent more requests to a rate-limited endpoint than its policy allows. */
  RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),

  /** The endpoint needs a Cloudflare Turnstile token and the request sent none. */
  TURNSTILE_REQUIRED(HttpStatus.BAD_REQUEST, "Bot check required"),

  /** Cloudflare refused the request's Turnstile token: invalid, expired or already used. */
  TURNSTILE_FAILED(HttpStatus.BAD_REQUEST, "Bot check failed");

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

package dev.manish.dishpatch.shared.idempotency;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes for the {@code Idempotency-Key} header. */
public enum IdempotencyErrorCode implements ErrorCode {

  /** The header is missing, empty, too long or holds characters other than visible ASCII. */
  IDEMPOTENCY_KEY_INVALID(HttpStatus.BAD_REQUEST, "Idempotency key missing or invalid"),

  /** The key was already used for a request with a different body. */
  IDEMPOTENCY_KEY_REUSED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency key already used for another request"),

  /** A request with the key started but never finished, so its result is unknown. */
  IDEMPOTENCY_KEY_IN_USE(HttpStatus.CONFLICT, "Idempotency key in use");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  IdempotencyErrorCode(HttpStatus status, String title) {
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

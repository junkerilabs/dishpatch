package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from card payments. */
public enum PaymentErrorCode implements ErrorCode {

  /**
   * The location has not turned on its own Stripe account, or its saved keys cannot be read, so it
   * cannot take card payments. There is no platform-wide fallback key.
   */
  PAYMENTS_NOT_CONFIGURED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Card payments are not set up at this location");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  PaymentErrorCode(HttpStatus status, String title) {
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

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
      HttpStatus.UNPROCESSABLE_CONTENT, "Card payments are not set up at this location"),

  /**
   * A webhook whose signature does not match the location's webhook secret, whose timestamp is
   * outside the tolerance (a replay), or that has no signature or body at all.
   */
  WEBHOOK_SIGNATURE_INVALID(HttpStatus.BAD_REQUEST, "Webhook signature is not valid");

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

package dev.manish.dishpatch.delivery.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the delivery module returns. */
public enum DeliveryErrorCode implements ErrorCode {

  /**
   * A webhook without the value its location agreed with DoorDash. A location that does not exist
   * or has not connected DoorDash gets the same answer, so it tells a caller nothing.
   */
  DELIVERY_WEBHOOK_REFUSED(HttpStatus.BAD_REQUEST, "Webhook refused");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  DeliveryErrorCode(HttpStatus status, String title) {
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

package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the pricing rules return. */
public enum PricingErrorCode implements ErrorCode {

  /** A tip below zero. */
  NEGATIVE_TIP(HttpStatus.BAD_REQUEST, "Tip cannot be negative"),

  /** A tip with more decimal places than the currency has (BR-019). */
  TIP_SCALE(HttpStatus.BAD_REQUEST, "Tip has too many decimal places"),

  /** A tip far above what the food costs, which is a slip of the finger. */
  TIP_TOO_HIGH(HttpStatus.UNPROCESSABLE_CONTENT, "Tip is too high"),

  /** A delivery order at a location that does not deliver. */
  DELIVERY_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "Delivery not offered");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  PricingErrorCode(HttpStatus status, String title) {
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

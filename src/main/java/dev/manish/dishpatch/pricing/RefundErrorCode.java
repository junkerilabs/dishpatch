package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the refund rules return. */
public enum RefundErrorCode implements ErrorCode {

  /** An amount that is not a positive number of whole cents. */
  REFUND_NOT_WHOLE_CENTS(HttpStatus.BAD_REQUEST, "Refund must be a positive amount in whole cents"),

  /** A unit count below one. */
  REFUND_NOT_WHOLE_UNITS(HttpStatus.BAD_REQUEST, "Refund must be whole units"),

  /** An item refund that names no items. */
  REFUND_NOTHING_SELECTED(HttpStatus.BAD_REQUEST, "No items selected"),

  /** An item that is not on the order. */
  REFUND_NOT_ON_ORDER(HttpStatus.UNPROCESSABLE_CONTENT, "Item not on this order"),

  /** More units than are left to refund on a line. */
  REFUND_MORE_THAN_LEFT(HttpStatus.UNPROCESSABLE_CONTENT, "More units than are left to refund"),

  /** Items whose share of the discount leaves nothing to pay back. */
  REFUND_NOTHING_LEFT(HttpStatus.UNPROCESSABLE_CONTENT, "Nothing left to refund for these items"),

  /** More money than is left after earlier refunds. */
  REFUND_EXCEEDS_REMAINING(
      HttpStatus.UNPROCESSABLE_CONTENT, "Refund exceeds the remaining order amount"),

  /** The order was already paid back in full. */
  REFUND_ALREADY_REFUNDED(HttpStatus.UNPROCESSABLE_CONTENT, "Order already fully refunded");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  RefundErrorCode(HttpStatus status, String title) {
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

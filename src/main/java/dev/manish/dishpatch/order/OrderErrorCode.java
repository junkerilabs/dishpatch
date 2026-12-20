package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the ordering module returns. */
public enum OrderErrorCode implements ErrorCode {

  /** No such order in the tenant, or one at a location the caller does not work at (BR-007). */
  ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "Order not found"),

  /** The order cannot move from its current status to the one asked for. */
  ORDER_STATUS_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "Order status change not allowed"),

  /** An online order whose payment has not arrived can only wait or be cancelled (BR-023). */
  ORDER_NOT_PAID(HttpStatus.UNPROCESSABLE_CONTENT, "Order not paid yet"),

  /** The customer asked to cancel after the kitchen started the order. */
  ORDER_CANCEL_TOO_LATE(HttpStatus.UNPROCESSABLE_CONTENT, "Order can no longer be cancelled"),

  /** A payment was reported for an order whose money was already paid back. */
  ORDER_ALREADY_REFUNDED(HttpStatus.CONFLICT, "Order already refunded"),

  /** A page cursor that this API did not hand out, or that was changed (KAN-97). */
  ORDER_CURSOR_INVALID(HttpStatus.BAD_REQUEST, "Invalid page cursor"),

  /** A report range that ends before it starts or covers more than 366 days (KAN-212). */
  REPORT_RANGE_INVALID(HttpStatus.BAD_REQUEST, "Invalid report range");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  OrderErrorCode(HttpStatus status, String title) {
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

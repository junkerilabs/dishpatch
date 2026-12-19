package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from menu changes. */
public enum MenuErrorCode implements ErrorCode {

  /**
   * A new order of categories that does not list every active category once, usually because the
   * menu changed since it was read.
   */
  CATEGORY_ORDER_MISMATCH(HttpStatus.CONFLICT, "Category order does not match the menu");

  private final HttpStatus status;
  private final String title;

  MenuErrorCode(HttpStatus status, String title) {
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

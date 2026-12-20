package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from menu changes. */
public enum MenuErrorCode implements ErrorCode {

  /**
   * A new order of categories that does not list every active category once, usually because the
   * menu changed since it was read.
   */
  CATEGORY_ORDER_MISMATCH(HttpStatus.CONFLICT, "Category order does not match the menu"),

  /** A new order of items that does not list every active item of the category once. */
  ITEM_ORDER_MISMATCH(HttpStatus.CONFLICT, "Item order does not match the category"),

  /** An item for one location put in another location's category. */
  ITEM_LOCATION_MISMATCH(
      HttpStatus.UNPROCESSABLE_CONTENT, "Item location does not match its category"),

  /** A location price or availability for an item that already belongs to one location. */
  ITEM_NOT_SHARED(HttpStatus.UNPROCESSABLE_CONTENT, "Only shared items have location settings"),

  /** An item added to or restored into an archived category. */
  CATEGORY_ARCHIVED(HttpStatus.UNPROCESSABLE_CONTENT, "Category is archived"),

  /** A sold-out time without sold out, or one already past. */
  INVALID_AVAILABILITY(HttpStatus.UNPROCESSABLE_CONTENT, "Availability is not valid");

  private final HttpStatus status;
  private final String title;

  /**
   * Pairs a code with the HTTP status and problem title it is reported with.
   *
   * @param status the HTTP status of the error response
   * @param title the short, fixed title of the problem
   */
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

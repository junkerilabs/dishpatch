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

  /** Choice limits a customer could not meet with the choices the group offers. */
  MODIFIER_LIMITS_INVALID(
      HttpStatus.UNPROCESSABLE_CONTENT, "Choice limits do not fit the group's choices"),

  /** A modifier group offered with an item it cannot belong to, or an archived one. */
  MODIFIER_GROUP_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "Modifier group cannot be offered"),

  /** A location's own availability for a choice of a group that belongs to one location. */
  MODIFIER_GROUP_NOT_SHARED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Only shared groups have location settings"),

  /**
   * A menu already holds as many active categories, items or modifier groups as it may: 200
   * categories, 2,000 items and 500 modifier groups in the brand-wide part and in each location's
   * own part (KAN-267). Archiving one frees a place.
   */
  MENU_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Menu limit reached"),

  /** The catering menu of a location that takes no catering orders (KAN-302). */
  CATERING_NOT_OFFERED(HttpStatus.NOT_FOUND, "Catering is not offered"),

  /** Staff marked an item sold out, or back, that a manager hid at the location (KAN-368). */
  ITEM_HIDDEN(HttpStatus.CONFLICT, "Item is hidden"),

  /**
   * A kitchen setup with two stations of one name, something made at two stations, or a station,
   * category or item the location does not have (KAN-369).
   */
  KITCHEN_SETUP_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Kitchen setup is not valid"),

  /**
   * A dining setup with two tables or two courses of one name, a category in two courses, or a
   * table, course or category the location does not have (KAN-485).
   */
  DINING_SETUP_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Table setup is not valid"),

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

package dev.manish.dishpatch.cart;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Why a cart is refused. Each code says which rule failed, so the storefront can tell the customer
 * what to change; the problem document also names the item, group or choice where there is one.
 */
public enum CartErrorCode implements ErrorCode {

  /** The location is closed, past its last-order time, closed early or paused by staff. */
  LOCATION_CLOSED(HttpStatus.CONFLICT, "Location is not taking orders"),

  /** A later time asked for at a location that takes no scheduled orders (KAN-298). */
  SCHEDULED_ORDERS_NOT_OFFERED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Scheduled orders are not offered"),

  /** A catering order at a location that takes none (KAN-304). */
  CATERING_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "Catering is not offered"),

  /** A catering order without the time it is wanted at. */
  CATERING_TIME_MISSING(HttpStatus.UNPROCESSABLE_CONTENT, "Catering needs a requested time"),

  /** Fewer or more of an item than a catering order takes. */
  CATERING_QUANTITY_INVALID(
      HttpStatus.UNPROCESSABLE_CONTENT, "Quantity does not meet the item's catering limits"),

  /** A subtotal above the largest catering order the location takes. */
  ABOVE_MAXIMUM_ORDER(HttpStatus.UNPROCESSABLE_CONTENT, "Order is above the maximum"),

  /** The time asked for has passed, or leaves the kitchen too little time. */
  REQUESTED_TIME_TOO_SOON(HttpStatus.UNPROCESSABLE_CONTENT, "Requested time is too soon"),

  /** The time asked for is past the last date the location takes orders for. */
  REQUESTED_TIME_TOO_FAR_AHEAD(HttpStatus.UNPROCESSABLE_CONTENT, "Requested time is too far ahead"),

  /** The location cannot have an order ready at the time asked for, such as while it is closed. */
  REQUESTED_TIME_NOT_AVAILABLE(HttpStatus.UNPROCESSABLE_CONTENT, "Requested time is not available"),

  /** An order to eat in, which only the restaurant's staff take (KAN-366). */
  FOR_HERE_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "Orders to eat in are not offered"),

  /** The location takes no pickup orders. */
  PICKUP_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "Pickup is not offered"),

  /** The location takes no delivery orders. */
  DELIVERY_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "Delivery is not offered"),

  /** A delivery order without a place to deliver to. */
  DELIVERY_PLACE_MISSING(HttpStatus.UNPROCESSABLE_CONTENT, "Delivery place is missing"),

  /** The place is in none of the location's delivery zones. */
  OUTSIDE_DELIVERY_ZONES(HttpStatus.UNPROCESSABLE_CONTENT, "Location does not deliver there"),

  /** More units over all lines than a customer orders without the restaurant's staff. */
  TOO_MANY_UNITS(HttpStatus.UNPROCESSABLE_CONTENT, "Order has too many items"),

  /** A cart with no lines. */
  CART_EMPTY(HttpStatus.UNPROCESSABLE_CONTENT, "Cart is empty"),

  /**
   * An item that is not on the location's menu: unknown, hidden, archived or another location's.
   */
  ITEM_NOT_ON_MENU(HttpStatus.UNPROCESSABLE_CONTENT, "Item is not on the menu"),

  /** An item that is sold out. */
  ITEM_SOLD_OUT(HttpStatus.CONFLICT, "Item is sold out"),

  /** A choice that none of the item's groups offers. */
  CHOICE_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "Choice is not offered with the item"),

  /** A choice picked more than once for one line. */
  CHOICE_REPEATED(HttpStatus.UNPROCESSABLE_CONTENT, "Choice is picked more than once"),

  /** A choice that cannot be chosen at the location now. */
  CHOICE_SOLD_OUT(HttpStatus.CONFLICT, "Choice is sold out"),

  /** Fewer or more choices in a group than its limits allow. */
  CHOICE_COUNT_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Choices do not meet the group's limits"),

  /** A subtotal under the location's minimum order for the fulfillment or delivery zone. */
  BELOW_MINIMUM_ORDER(HttpStatus.UNPROCESSABLE_CONTENT, "Order is below the minimum");

  private final HttpStatus status;
  private final String title;

  CartErrorCode(HttpStatus status, String title) {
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

package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the ordering module returns. */
public enum OrderErrorCode implements ErrorCode {

  /** No such order in the tenant, or one at a location the caller does not work at (BR-007). */
  ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "Order not found"),

  /** The order cannot move from its current status to the one asked for. */
  ORDER_STATUS_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "Order status change not allowed"),

  /** A customer can't delete their account while an order of theirs is not finished. */
  CUSTOMER_HAS_OPEN_ORDER(HttpStatus.CONFLICT, "An order is still open"),

  /**
   * An online order whose payment has not arrived can only wait or be cancelled (BR-023), and an
   * order at a till is paid before it is handed over (KAN-375).
   */
  ORDER_NOT_PAID(HttpStatus.UNPROCESSABLE_CONTENT, "Order not paid yet"),

  /** The customer asked to cancel after the kitchen started the order. */
  ORDER_CANCEL_TOO_LATE(HttpStatus.UNPROCESSABLE_CONTENT, "Order can no longer be cancelled"),

  /**
   * Only managers and owners cancel a card-paid order, which gives the money back, and an order
   * taken at a till or handed over once.
   */
  ORDER_CANCEL_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "A manager has to cancel this order"),

  /** The order had been handed over once, so its history says why it is cancelled all the same. */
  ORDER_CANCEL_NEEDS_REASON(HttpStatus.UNPROCESSABLE_CONTENT, "Say why this order is cancelled"),

  /** Handing it over was the only record that it was paid, so a manager takes that back. */
  ORDER_UNDO_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "A manager has to take this back"),

  /** Guests sit at a table for an open order to eat in (KAN-485). */
  ORDER_NOT_SEATABLE(HttpStatus.UNPROCESSABLE_CONTENT, "Nobody sits down for this order"),

  /** An order is ready or handed over once the kitchen got all of it (KAN-486). */
  ORDER_COURSE_HELD(HttpStatus.UNPROCESSABLE_CONTENT, "A course was not sent to the kitchen yet"),

  /** Another till sent the course already, or its dishes were taken off. */
  ORDER_COURSE_NOT_HELD(HttpStatus.UNPROCESSABLE_CONTENT, "No dish of this course is waiting"),

  /** Dishes go to another open check of the same kind, and nothing was taken off this one. */
  ORDER_NOT_JOINABLE(HttpStatus.UNPROCESSABLE_CONTENT, "These checks can't be put together"),

  /** The kitchen already has the dish, so the day's report says why it came off (KAN-508). */
  TAKE_OFF_NEEDS_REASON(HttpStatus.UNPROCESSABLE_CONTENT, "Say why this comes off"),

  /** The kitchen already has the dish, and the owner wants a manager to agree. */
  TAKE_OFF_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "Taking this off needs a manager"),

  /** Staff take something off only an order they took themselves, before it is paid (KAN-376). */
  DISCOUNT_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "This order takes no staff discount"),

  /** The discount is above what the owner lets staff give without a manager. */
  DISCOUNT_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "Discount needs a manager"),

  /** The owner has no service charge, or serves at no tables. */
  SERVICE_CHARGE_NOT_SET(HttpStatus.UNPROCESSABLE_CONTENT, "No service charge is set"),

  /** The group is charged for service by the owner's rule. */
  SERVICE_CHARGE_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "Taking this off needs a manager"),

  /** Staff leave the tax off only an order they took themselves, before it is paid (KAN-491). */
  TAX_EXEMPTION_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "This order has to be taxed"),

  /** Somebody has to see the buyer's certificate, because the restaurant owes the tax. */
  TAX_EXEMPTION_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "Leaving the tax off needs a manager"),

  /** Points and coupons come off an order that staff took, until somebody pays (KAN-499). */
  REWARDS_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "Points and coupons can't be used now"),

  /** Staff change only an order they took themselves, before it is paid. */
  ORDER_NOT_CHANGEABLE(HttpStatus.UNPROCESSABLE_CONTENT, "This order can no longer be changed"),

  /** An item with a name and price of its own is sold only at a paired till. */
  CUSTOM_ITEM_NOT_AT_TILL(HttpStatus.UNPROCESSABLE_CONTENT, "Custom items are sold at a till"),

  /** An order made without a connection comes from the paired till that made it (KAN-382). */
  OFFLINE_ORDER_NOT_AT_TILL(
      HttpStatus.UNPROCESSABLE_CONTENT, "Offline orders are sent by a paired till"),

  /** A till sent an order it took longer ago than one is kept for. */
  OFFLINE_ORDER_TOO_OLD(HttpStatus.UNPROCESSABLE_CONTENT, "The order was taken too long ago"),

  /** The same order from a till is being saved by another request; sending it again finds it. */
  OFFLINE_ORDER_IN_USE(HttpStatus.CONFLICT, "The order is being saved"),

  /** The customer staff put on an order never ordered at the location. */
  CUSTOMER_NOT_FOUND(HttpStatus.UNPROCESSABLE_CONTENT, "No such customer"),

  /** A call was reported for a location that keeps none. */
  CALLER_ID_OFF(HttpStatus.UNPROCESSABLE_CONTENT, "Caller ID is off"),

  /** Staff wrote down who called, but the caller hid their number. */
  CALLER_HIDDEN(HttpStatus.UNPROCESSABLE_CONTENT, "The caller hid their number"),

  /** An order paid at a till is cancelled only once its money went back (KAN-375). */
  ORDER_CASH_NOT_RETURNED(HttpStatus.UNPROCESSABLE_CONTENT, "The cash has not been given back"),

  /** An order for as soon as possible has no time to move (KAN-301). */
  ORDER_NOT_SCHEDULED(HttpStatus.UNPROCESSABLE_CONTENT, "Order is not scheduled"),

  /** Staff asked to move an order after the kitchen started it, or after it was cancelled. */
  ORDER_RESCHEDULE_TOO_LATE(
      HttpStatus.UNPROCESSABLE_CONTENT, "Order can no longer be moved to another time"),

  /** The location already has as many catering orders for the date as it takes (KAN-304). */
  CATERING_DAY_FULL(HttpStatus.CONFLICT, "Catering is full that day"),

  /** The kitchen touched an order that the location has not accepted (KAN-370). */
  ORDER_NOT_IN_KITCHEN(HttpStatus.CONFLICT, "Order is not in the kitchen"),

  /** A station finished or recalled an order that has none of its dishes (KAN-370). */
  STATION_NOT_ON_ORDER(HttpStatus.UNPROCESSABLE_CONTENT, "Station has no part in the order"),

  /** A payment was reported for an order whose money was already paid back. */
  ORDER_ALREADY_REFUNDED(HttpStatus.CONFLICT, "Order already refunded"),

  /** A page cursor that this API did not hand out, or that was changed (KAN-97). */
  ORDER_CURSOR_INVALID(HttpStatus.BAD_REQUEST, "Invalid page cursor"),

  /**
   * A payment method the location does not take, or one that does not fit the fulfillment, such as
   * cash on delivery for pickup (KAN-193).
   */
  PAYMENT_METHOD_NOT_ACCEPTED(HttpStatus.UNPROCESSABLE_CONTENT, "Payment method not accepted"),

  /**
   * An online order whose total is above zero but below the smallest amount a card can be charged
   * in the location's currency (KAN-279).
   */
  ORDER_BELOW_CARD_MINIMUM(HttpStatus.UNPROCESSABLE_CONTENT, "Total too small for a card payment"),

  /**
   * The customer's loyalty balance or reward changed between pricing the order and spending the
   * points, so the order was not placed; checking out again prices it afresh (KAN-124).
   */
  LOYALTY_DISCOUNT_CHANGED(HttpStatus.CONFLICT, "Loyalty discount changed"),

  /**
   * The order comes to another total than the customer was shown, such as after a price change, so
   * it was not placed. The problem's {@code total} says what it costs now.
   */
  ORDER_TOTAL_CHANGED(HttpStatus.CONFLICT, "Order total changed"),

  /** A delivery order without a street address to deliver to (KAN-193). */
  DELIVERY_ADDRESS_MISSING(HttpStatus.UNPROCESSABLE_CONTENT, "Delivery address is missing"),

  /** A guest's order without the guest's name, email and phone, or a customer's with them. */
  GUEST_DETAILS_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Guest details are not valid"),

  /** A report range that ends before it starts or covers more than 366 days (KAN-212). */
  REPORT_RANGE_INVALID(HttpStatus.BAD_REQUEST, "Invalid report range"),

  /**
   * A program sent an order under the id of another one (KAN-437), as when a till that is not ours
   * counts from the start again. The order that is here stays as it is.
   */
  EXTERNAL_ID_REUSED(HttpStatus.CONFLICT, "Another order has this id"),

  /** An email program sent an order from a place that the restaurant has not set live (KAN-444). */
  EMAIL_SOURCE_NOT_LIVE(HttpStatus.CONFLICT, "Orders from there don't come in now"),

  /** The caller already holds as many live order streams as one person may (KAN-107). */
  TOO_MANY_LIVE_STREAMS(HttpStatus.TOO_MANY_REQUESTS, "Too many live screens open"),

  /** This instance is full, stopping, or has lost the connection live updates come over. */
  LIVE_UPDATES_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Live updates are not available");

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

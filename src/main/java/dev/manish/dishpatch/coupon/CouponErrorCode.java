package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Why an order cannot use a coupon, checked in the order listed here, and why a coupon's terms
 * cannot be saved.
 */
public enum CouponErrorCode implements ErrorCode {

  /** No coupon with that code, in any case. */
  COUPON_NOT_FOUND(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon not found"),

  /** The coupon is archived, outside its dates, or every use is taken. */
  COUPON_NOT_VALID(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon is not valid now"),

  /** The coupon is limited to other locations. */
  COUPON_WRONG_LOCATION(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon is not valid at this location"),

  /** A code for one guest (KAN-515), on an order for another address. */
  COUPON_NOT_FOR_GUEST(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon is for another guest"),

  /** A guest used a coupon that depends on who the customer is. */
  COUPON_SIGN_IN_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "Sign in to use this coupon"),

  /** The coupon is limited to other customers. */
  COUPON_NOT_FOR_CUSTOMER(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon is not for this customer"),

  /** A one-time coupon the customer already used. */
  COUPON_ALREADY_USED(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon already used"),

  /** The customer used the coupon as many times as it allows. */
  COUPON_CUSTOMER_LIMIT(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon use limit reached"),

  /** A first-order coupon on a later order. */
  COUPON_FIRST_ORDER_ONLY(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon is for a first order only"),

  /** The subtotal is under the coupon's minimum order. */
  COUPON_MINIMUM_ORDER(HttpStatus.UNPROCESSABLE_CONTENT, "Order is under the coupon's minimum"),

  /** The coupon is limited to items or categories the order does not have. */
  COUPON_NO_ELIGIBLE_ITEMS(
      HttpStatus.UNPROCESSABLE_CONTENT, "Coupon does not apply to these items"),

  /** The coupon takes nothing off this order, so using it would only spend a use (BR-024). */
  COUPON_NO_DISCOUNT(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon takes nothing off this order"),

  /**
   * What comes off the order without a code saves the guest as much or more, so no use is spent.
   */
  COUPON_SAVES_LESS(
      HttpStatus.UNPROCESSABLE_CONTENT, "The discount on this order already saves as much"),

  /**
   * Coupon terms that do not fit the coupon's type, or amounts, dates or limits that make no sense.
   * Not a reason to refuse an order: it comes from creating or changing a coupon.
   */
  COUPON_TERMS_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Coupon terms are not valid"),

  /** Another coupon of the tenant has the same code, in any case. */
  COUPON_CODE_TAKEN(HttpStatus.CONFLICT, "Coupon code already in use"),

  /** A location, customer, menu item or category the coupon names does not exist. */
  COUPON_TARGET_NOT_FOUND(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "Coupon names a location, customer or item that does not exist"),

  /** The terms of a discount without a code do not fit its type, or make no sense. */
  DISCOUNT_TERMS_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Discount terms are not valid"),

  /** A location, menu item or category a discount names does not exist. */
  DISCOUNT_TARGET_NOT_FOUND(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "Discount names a location, item or category that does not exist");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  CouponErrorCode(HttpStatus status, String title) {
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

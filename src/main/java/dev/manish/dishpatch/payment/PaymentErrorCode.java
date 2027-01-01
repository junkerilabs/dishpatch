package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from payments. */
public enum PaymentErrorCode implements ErrorCode {

  /**
   * The location has not turned on its own Stripe account, or its saved keys cannot be read, so it
   * cannot take card payments. There is no platform-wide fallback key.
   */
  PAYMENTS_NOT_CONFIGURED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Card payments are not set up at this location"),

  /**
   * A webhook whose signature does not match the location's webhook secret, whose timestamp is
   * outside the tolerance (a replay), or that has no signature or body at all.
   */
  WEBHOOK_SIGNATURE_INVALID(HttpStatus.BAD_REQUEST, "Webhook signature is not valid"),

  /**
   * The order is paid in cash, was cancelled, or its total is zero, so there is nothing to pay by
   * card.
   */
  PAYMENT_NOT_NEEDED(HttpStatus.UNPROCESSABLE_CONTENT, "This order takes no card payment"),

  /** The order's payment has already arrived. */
  ORDER_ALREADY_PAID(HttpStatus.CONFLICT, "Order already paid"),

  /**
   * Connecting an existing Stripe account did not finish: the owner declined on Stripe's page, the
   * link expired or was already used, or Stripe refused the code. Nothing changed; start again.
   */
  PAYMENT_CONNECT_REFUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Stripe account was not connected"),

  /** The location already has a Stripe account, so another cannot be connected to it. */
  PAYMENT_ACCOUNT_EXISTS(HttpStatus.CONFLICT, "Location already has a Stripe account"),

  /**
   * The card was declined, or its details expired or were never entered, so the customer enters
   * them again or tries another card.
   */
  PAYMENT_CARD_REFUSED(HttpStatus.UNPROCESSABLE_CONTENT, "The card was not accepted"),

  /**
   * The payment is already being confirmed or is waiting for the customer's bank, so it cannot take
   * another card now.
   */
  PAYMENT_IN_PROGRESS(HttpStatus.CONFLICT, "The payment is already being confirmed"),

  /**
   * The total is below the smallest amount Stripe charges a card in the order's currency (KAN-279).
   */
  PAYMENT_AMOUNT_TOO_SMALL(HttpStatus.UNPROCESSABLE_CONTENT, "Total too small for a card payment"),

  /** Stripe could not be reached or refused the call; trying again later may work. */
  PAYMENT_PROVIDER_FAILED(HttpStatus.BAD_GATEWAY, "The payment provider did not answer"),

  /**
   * Nothing to give back this way: the order was not paid, or it was paid by card and cash was
   * asked for, or the other way round.
   */
  REFUND_NOT_REFUNDABLE(HttpStatus.UNPROCESSABLE_CONTENT, "This order takes no such refund"),

  /** Cash goes in and out of a till's drawer only while it is open (KAN-375). */
  DRAWER_NOT_OPEN(HttpStatus.CONFLICT, "The cash drawer is not open"),

  /** A till has one open drawer session at a time (KAN-377). */
  DRAWER_ALREADY_OPEN(HttpStatus.CONFLICT, "The cash drawer is already open"),

  /**
   * Taking cash out, opening the drawer for no sale, counting it and reading what it came to are a
   * manager's or an owner's, or need one's approval (KAN-377).
   */
  DRAWER_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "The cash drawer needs a manager"),

  /** Only the last drawer session of a till is opened again after it was closed (KAN-498). */
  DRAWER_NOT_LAST(HttpStatus.UNPROCESSABLE_CONTENT, "A newer drawer was opened on this till"),

  /** No more cash comes out of a drawer than its session put in. */
  DRAWER_TOO_LITTLE_CASH(HttpStatus.UNPROCESSABLE_CONTENT, "Not enough cash in the drawer"),

  /** The order is paid online, was cancelled, or comes to nothing, so no till takes cash for it. */
  CASH_NOT_TAKEN(HttpStatus.UNPROCESSABLE_CONTENT, "This order takes no cash"),

  /**
   * The order is paid online, was cancelled, or comes to nothing, so no till records a card for it.
   */
  CARD_NOT_TAKEN(HttpStatus.UNPROCESSABLE_CONTENT, "This order takes no card here"),

  /** The location never had this way to pay, or a manager hid it (KAN-461). */
  CUSTOM_TENDER_NOT_OFFERED(HttpStatus.UNPROCESSABLE_CONTENT, "This way to pay is not offered"),

  /**
   * What a manager asked for would leave the tills with ways to pay that staff can't tell apart.
   */
  CUSTOM_TENDERS_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "The ways to pay are not valid"),

  /** The guest gave less than the order comes to. */
  CASH_TOO_LITTLE(HttpStatus.UNPROCESSABLE_CONTENT, "Not enough cash"),

  /**
   * A part of the order is paid, so it takes no payment of its whole total. A till that knows of
   * part payments takes the rest.
   */
  ORDER_PART_PAID(HttpStatus.CONFLICT, "Part of this order is paid"),

  /**
   * Something else is left to pay than the till showed: another till took a part, or staff changed
   * the order.
   */
  ORDER_DUE_CHANGED(HttpStatus.CONFLICT, "What is left to pay has changed"),

  /** More than is left to pay, or dishes that are paid already or not on the order. */
  PART_PAYMENT_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "This part can't be paid"),

  /**
   * The payment takes no such change: its order was cancelled or refunded, money went back on it,
   * or it was made online.
   */
  TILL_PAYMENT_NOT_CHANGEABLE(
      HttpStatus.UNPROCESSABLE_CONTENT, "This payment can no longer be changed"),

  /** More than the payment took, or than the order has to give back. */
  TILL_RETURN_TOO_MUCH(HttpStatus.UNPROCESSABLE_CONTENT, "That is more than goes back"),

  /** No gift card of the restaurant has the code (KAN-500). */
  GIFT_CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "No such gift card"),

  /** The gift card was lost and blocked, or another one took its place. */
  GIFT_CARD_BLOCKED(HttpStatus.UNPROCESSABLE_CONTENT, "This gift card is blocked"),

  /** The gift card has nothing left. */
  GIFT_CARD_EMPTY(HttpStatus.UNPROCESSABLE_CONTENT, "Nothing is left on this gift card"),

  /** More than a gift card holds, or more than is left on it. */
  GIFT_CARD_AMOUNT_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "This amount doesn't fit the card"),

  /** No owner switched selling gift cards on. */
  GIFT_CARDS_NOT_SOLD(HttpStatus.UNPROCESSABLE_CONTENT, "Gift cards are not sold here"),

  /** A till sold the gift card, so no card that paid for it online can get the money back. */
  GIFT_CARD_NOT_BOUGHT_ONLINE(
      HttpStatus.UNPROCESSABLE_CONTENT, "This gift card was not bought on the website"),

  /** The location has no such reader in its Stripe account (KAN-374). */
  CARD_READER_NOT_FOUND(HttpStatus.NOT_FOUND, "No such card reader"),

  /** Stripe knows no reader that shows this code now: it was mistyped or ran out. */
  CARD_READER_CODE_REFUSED(
      HttpStatus.UNPROCESSABLE_CONTENT, "The code of the card reader was not accepted"),

  /** The reader has no power or no internet, so it gets no payment. */
  CARD_READER_OFFLINE(HttpStatus.CONFLICT, "The card reader is offline"),

  /** The reader is taking another payment, or is charging a card at this moment. */
  CARD_READER_BUSY(HttpStatus.CONFLICT, "The card reader is busy"),

  /** The refund is above the restaurant's limit for managers, so an owner must ask for it. */
  REFUND_NEEDS_OWNER(HttpStatus.FORBIDDEN, "Refund needs an owner");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  PaymentErrorCode(HttpStatus status, String title) {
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

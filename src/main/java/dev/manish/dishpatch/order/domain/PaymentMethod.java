package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.Fulfillment;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** How the customer pays. */
public enum PaymentMethod {
  /** By card online through Stripe, before the order is made. */
  ONLINE,
  /** In person when collecting. */
  CASH_ON_PICKUP,
  /** In person when the order is delivered. */
  CASH_ON_DELIVERY,
  /**
   * In cash, taken at a paired till (KAN-375). An order gets this once the cash is taken, whatever
   * its customer chose before; nobody places an order with it.
   */
  CASH_AT_TILL,
  /**
   * By card at a paired till, on the restaurant's own card machine: staff charged it there and the
   * till only records it. Like cash at a till, an order gets this once it is paid.
   */
  CARD_AT_TILL,
  /**
   * To Grubhub, which pays the restaurant later: the guest ordered there and staff recorded it at a
   * paired till (KAN-460).
   */
  GRUBHUB,
  /** To DoorDash, as with {@link #GRUBHUB}. */
  DOORDASH,
  /** To Uber Eats, as with {@link #GRUBHUB}. */
  UBER_EATS,
  /**
   * With a way to pay that the location's managers added, such as a house gift voucher (KAN-461).
   * The order says which.
   */
  CUSTOM_TENDER,
  /**
   * In more than one way at a paired till, such as half in cash and half on the card machine. The
   * order's tenders say how much each way.
   */
  SPLIT,
  /** At a till, with one or several of the restaurant's own gift cards (KAN-500). */
  GIFT_CARD,
  /**
   * Where the order was made, such as DoorDash or another till (KAN-435). That place takes the
   * money and gives it back; nothing here charges it, refunds it or takes a fee on it.
   */
  ELSEWHERE;

  /** The delivery services that collect the guest's money, and in most states the sales tax too. */
  public static final Set<PaymentMethod> DELIVERY_SERVICES =
      Collections.unmodifiableSet(EnumSet.of(GRUBHUB, DOORDASH, UBER_EATS));

  /**
   * How an order that staff take is to be paid, until a till takes its payment.
   *
   * @param fulfillment how the order reaches the guest
   * @return in person, at the door for a delivery and at the restaurant for any other
   */
  public static PaymentMethod onHandover(Fulfillment fulfillment) {
    return fulfillment == Fulfillment.DELIVERY ? CASH_ON_DELIVERY : CASH_ON_PICKUP;
  }

  /**
   * Whether customers place orders with this method.
   *
   * @return false for a way an order was paid later, or somewhere else
   */
  public boolean offeredAtCheckout() {
    return !isTakenAtTill() && this != ELSEWHERE;
  }

  /**
   * Whether an order gets this method when a till takes its payment.
   *
   * @return true for cash and cards taken there, for what a delivery service collected, and for the
   *     location's own ways to pay
   */
  public boolean isTakenAtTill() {
    return this == CASH_AT_TILL
        || this == CARD_AT_TILL
        || this == CUSTOM_TENDER
        || this == SPLIT
        || this == GIFT_CARD
        || isDeliveryService();
  }

  /**
   * Whether a delivery service holds the guest's money.
   *
   * @return true for the {@link #DELIVERY_SERVICES}
   */
  public boolean isDeliveryService() {
    return DELIVERY_SERVICES.contains(this);
  }
}

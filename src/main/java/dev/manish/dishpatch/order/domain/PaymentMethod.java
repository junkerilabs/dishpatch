package dev.manish.dishpatch.order.domain;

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
   * Where the order was made, such as DoorDash or another till (KAN-435). That place takes the
   * money and gives it back; nothing here charges it, refunds it or takes a fee on it.
   */
  ELSEWHERE;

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
   * @return true for cash and cards taken there
   */
  public boolean isTakenAtTill() {
    return this == CASH_AT_TILL || this == CARD_AT_TILL;
  }
}

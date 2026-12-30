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
  CASH_AT_TILL;

  /**
   * Whether customers place orders with this method.
   *
   * @return false for a way an order was paid later
   */
  public boolean offeredAtCheckout() {
    return this != CASH_AT_TILL;
  }
}

package dev.manish.dishpatch.order.domain;

/** How the customer pays. */
public enum PaymentMethod {
  /** By card online through Stripe, before the order is made. */
  ONLINE,
  /** In person when collecting. */
  CASH_ON_PICKUP,
  /** In person when the order is delivered. */
  CASH_ON_DELIVERY
}

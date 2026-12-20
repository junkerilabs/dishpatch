package dev.manish.dishpatch.pricing;

/** How the customer gets the order, which decides whether a delivery fee applies. */
public enum Fulfillment {
  /** The customer collects the order at the location. */
  PICKUP,

  /** The location delivers the order. */
  DELIVERY
}

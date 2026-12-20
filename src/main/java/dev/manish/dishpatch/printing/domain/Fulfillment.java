package dev.manish.dishpatch.printing.domain;

/** How the customer gets the order. */
public enum Fulfillment {
  /** The customer collects the order. */
  PICKUP,
  /** The restaurant delivers the order. */
  DELIVERY
}

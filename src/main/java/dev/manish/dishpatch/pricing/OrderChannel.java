package dev.manish.dishpatch.pricing;

/**
 * Where an order was placed (KAN-365). The server decides it from who is calling; no request names
 * it. It sits beside {@link Fulfillment}, so the fee rules can read it as well as the orders.
 */
public enum OrderChannel {
  /** The restaurant's website, by a customer or a guest. */
  WEBSITE,

  /** A till, by the restaurant's staff. */
  TILL,

  /** A phone app. */
  APP
}

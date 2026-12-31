package dev.manish.dishpatch.pricing;

/**
 * Where an order was placed (KAN-365). The server decides it from who is calling; only a program
 * that brings orders from outside names one, and only one that {@link #isExternal}. It sits beside
 * {@link Fulfillment}, so the fee rules can read it as well as the orders.
 */
public enum OrderChannel {
  /** The restaurant's website, by a customer or a guest. */
  WEBSITE,

  /** A till, by the restaurant's staff. */
  TILL,

  /** A phone app. */
  APP,

  /** The DoorDash marketplace (KAN-434). */
  DOORDASH,

  /** The Grubhub marketplace (KAN-434). */
  GRUBHUB,

  /** A website of the restaurant that is not ours, such as the one it had before (KAN-434). */
  OTHER_WEBSITE,

  /** A till that is not ours, which the restaurant uses beside or before ours (KAN-434). */
  OTHER_TILL;

  /**
   * Whether the order was made, priced and paid somewhere else, and only its copy is here.
   *
   * @return false for the restaurant's own website, tills and app
   */
  public boolean isExternal() {
    return switch (this) {
      case WEBSITE, TILL, APP -> false;
      case DOORDASH, GRUBHUB, OTHER_WEBSITE, OTHER_TILL -> true;
    };
  }
}

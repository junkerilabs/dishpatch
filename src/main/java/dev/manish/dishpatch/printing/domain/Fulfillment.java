package dev.manish.dishpatch.printing.domain;

/** How the customer gets the order. */
public enum Fulfillment {
  /** The customer collects the order. */
  PICKUP,
  /** The restaurant delivers the order. */
  DELIVERY,
  /** The customer eats at the restaurant. */
  FOR_HERE;

  /**
   * The kind of order as tickets and receipts print it.
   *
   * @return such as {@code FOR HERE}
   */
  public String printed() {
    return name().replace('_', ' ');
  }
}

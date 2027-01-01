package dev.manish.dishpatch.printing.domain;

/** What a print job printed. */
public enum PrintDocument {
  /** The ticket the kitchen cooks from. */
  KITCHEN_TICKET,
  /** The receipt for the customer. */
  CUSTOMER_RECEIPT,
  /** A short page that proves a printer works; it belongs to no order. */
  TEST_PAGE,
  /** What a till's drawer session came to (KAN-377); it belongs to no order. */
  DRAWER_REPORT,
  /** What a location sold on one day (KAN-496); it belongs to no order. */
  DAY_SALES,
  /** The slip of a gift card that the guest takes home (KAN-500); it belongs to no order. */
  GIFT_CARD;

  /**
   * Whether the document is about an order.
   *
   * @return true for a ticket and a receipt
   */
  public boolean isOfOrder() {
    return this == KITCHEN_TICKET || this == CUSTOMER_RECEIPT;
  }
}

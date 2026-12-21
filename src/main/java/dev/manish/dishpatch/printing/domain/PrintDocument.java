package dev.manish.dishpatch.printing.domain;

/** What a print job printed. */
public enum PrintDocument {
  /** The ticket the kitchen cooks from. */
  KITCHEN_TICKET,
  /** The receipt for the customer. */
  CUSTOMER_RECEIPT,
  /** A short page that proves a printer works; it belongs to no order. */
  TEST_PAGE
}

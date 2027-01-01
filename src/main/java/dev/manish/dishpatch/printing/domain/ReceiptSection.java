package dev.manish.dishpatch.printing.domain;

/** Parts of the customer receipt a location can hide. Everything shows by default. */
public enum ReceiptSection {
  /** The location's address under its name. */
  STORE_ADDRESS,
  /** The location's phone number. */
  STORE_PHONE,
  /** When the order was placed. */
  PLACED_TIME,
  /** When the order is due. */
  DUE_TIME,
  /** The customer's phone number. */
  CUSTOMER_PHONE,
  /** The delivery address and contact block, with the note for the driver. */
  DELIVERY_ADDRESS,
  /** Item and add-on prices. */
  ITEM_PRICES,
  /** What each add-on costs, after its name. The item's amount includes it either way. */
  ADD_ON_PRICES,
  /** Each item's notes. */
  ITEM_NOTES,
  /** The note for the whole order. */
  ORDER_NOTES,
  /** Subtotal, fees, tax, discount and tip above the total. */
  TOTALS_BREAKDOWN,
  /** How the order is paid, and the line that says whether staff take money. */
  PAYMENT_STAMP
}

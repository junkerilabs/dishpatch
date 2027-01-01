package dev.manish.dishpatch.notification.domain;

/** What a person on the team can choose to hear about on their phone, at each location. */
public enum StaffEvent {
  /** A diner or guest placed an order. One that staff took themselves is no news to them. */
  NEW_ORDER,
  /** An order was cancelled. */
  CANCELLED_ORDER,
  /** An order's ticket or receipt did not print. */
  PRINT_FAILED,
  /** A printer went offline, and was still offline a little later. */
  PRINTER_OFFLINE,
  /** A guest booked a table. */
  NEW_RESERVATION,
  /** A bank questions a card payment. Only owners hear of it, as with its email. */
  CARD_DISPUTE;

  /**
   * Whether only owners get it.
   *
   * @return true for what staff and managers do not see
   */
  public boolean ownersOnly() {
    return this == CARD_DISPUTE;
  }
}

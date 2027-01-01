package dev.manish.dishpatch.payment.domain;

/** What moved a gift card's balance (KAN-500). */
public enum GiftCardEntryKind {
  /** A guest bought the card. */
  SOLD,
  /** A guest paid for more on it. */
  ADDED,
  /** It paid for an order, or for a part of one. */
  SPENT,
  /** A refund went back on it. */
  PUT_BACK,
  /** What was left went back to the guest as money. */
  PAID_OUT,
  /** What was left on a lost card, on the card that took its place. */
  MOVED_IN,
  /** What was left on a lost card, when another card took its place. */
  MOVED_OUT
}

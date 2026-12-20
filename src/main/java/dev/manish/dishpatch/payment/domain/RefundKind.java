package dev.manish.dishpatch.payment.domain;

/** What a refund gives back (KAN-117). */
public enum RefundKind {
  /** Everything left on the order, fees and tip included. */
  FULL,
  /** An amount staff choose. */
  AMOUNT,
  /** Some units of some lines, with their share of tax and discount. */
  ITEMS
}

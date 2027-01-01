package dev.manish.dishpatch.shared.idempotency;

/**
 * The requests that take an idempotency key. A key is scoped to one operation, so the same key on
 * an order and on a payment are two separate keys. The names are stored, so renaming one needs a
 * migration.
 */
public enum IdempotentOperation {

  /** Placing an order. */
  CREATE_ORDER,

  /** Starting a payment for an order. */
  CREATE_PAYMENT,

  /** Asking for a refund of an order. */
  REFUND_ORDER,

  /** Booking a table for a party. */
  CREATE_RESERVATION,

  /** Moving cash in or out of a till's drawer without a sale. */
  MOVE_DRAWER_CASH,

  /** Selling a gift card, adding to one or paying it out. */
  MOVE_GIFT_CARD
}

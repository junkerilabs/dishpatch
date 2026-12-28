package dev.manish.dishpatch.printing.domain;

/** What the payment stamp on a receipt tells staff about taking money. */
public enum PaymentState {
  /** Paid online, or in cash at handoff; staff must not charge again. */
  PAID,
  /** To be paid in cash at handoff. */
  COLLECT_CASH,
  /** Online payment not confirmed yet; staff check before handing the order over. */
  PENDING,
  /** Paid, then refunded in full or in part. */
  REFUNDED
}

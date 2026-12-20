package dev.manish.dishpatch.payment.domain;

/** Where a refund stands. */
public enum RefundStatus {
  /** Recorded and sent, or about to be sent, to the payment provider. */
  PENDING,
  /** The provider gave the money back. */
  SUCCEEDED,
  /** The provider could not give the money back. */
  FAILED
}

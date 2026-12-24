package dev.manish.dishpatch.payment.domain;

/** Where a payout to a restaurant's bank stands (KAN-319). */
public enum PayoutStatus {
  /** Made, but not sent to the bank yet. */
  PENDING,
  /** On its way to the bank. */
  IN_TRANSIT,
  /** Sent, and expected at the bank by its arrival date. */
  PAID,
  /** The bank refused it, and the money went back to the Stripe balance. */
  FAILED,
  /** Cancelled before it was sent. */
  CANCELED;

  /**
   * Whether the money has yet to arrive.
   *
   * @return true while the payout is waiting or on its way
   */
  public boolean isUpcoming() {
    return this == PENDING || this == IN_TRANSIT;
  }
}

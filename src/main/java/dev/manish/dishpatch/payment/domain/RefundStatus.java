package dev.manish.dishpatch.payment.domain;

/** Where a refund stands. */
public enum RefundStatus {
  /** Recorded and sent, or about to be sent, to the payment provider. */
  PENDING,
  /** The provider gave the money back. */
  SUCCEEDED,
  /** The provider could not give the money back. */
  FAILED;

  /**
   * Reads Stripe's status of a refund. A cancelled refund gave nothing back, so it counts as
   * failed; {@code pending}, {@code requires_action} and any status Stripe adds later are still
   * pending.
   *
   * @param stripeStatus Stripe's status, such as {@code succeeded}
   * @return the status
   */
  public static RefundStatus fromStripe(String stripeStatus) {
    return switch (String.valueOf(stripeStatus)) {
      case "succeeded" -> SUCCEEDED;
      case "failed", "canceled" -> FAILED;
      default -> PENDING;
    };
  }
}

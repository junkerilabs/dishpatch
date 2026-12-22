package dev.manish.dishpatch.payment.domain;

/** Where a refund was made (KAN-224). */
public enum RefundSource {
  /** A manager or owner asked for it in Dishpatch. */
  DISHPATCH,
  /** Someone made it in the restaurant's own Stripe Dashboard. */
  STRIPE_DASHBOARD
}

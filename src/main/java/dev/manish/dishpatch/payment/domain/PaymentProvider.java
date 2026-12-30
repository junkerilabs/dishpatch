package dev.manish.dishpatch.payment.domain;

/** Who holds the money a payment collected. */
public enum PaymentProvider {

  /** The location's own Stripe account, through its connected account (KAN-213). */
  STRIPE,

  /** Nobody else: the cash is in a till's drawer (KAN-375). */
  CASH
}

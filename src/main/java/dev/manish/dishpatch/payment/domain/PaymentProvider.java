package dev.manish.dishpatch.payment.domain;

/** Who holds the money a payment collected. */
public enum PaymentProvider {

  /** The location's own Stripe account, through its connected account (KAN-213). */
  STRIPE,

  /** Nobody else: the cash is in a till's drawer (KAN-375). */
  CASH,
  /** A card that staff charged on the restaurant's own machine, which the till only records. */
  CARD_MACHINE
}

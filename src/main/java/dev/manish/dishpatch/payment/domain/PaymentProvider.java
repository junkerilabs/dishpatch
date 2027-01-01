package dev.manish.dishpatch.payment.domain;

/** Who holds the money a payment collected. */
public enum PaymentProvider {

  /** The location's own Stripe account, through its connected account (KAN-213). */
  STRIPE,

  /** Nobody else: the cash is in a till's drawer (KAN-375). */
  CASH,
  /** A card that staff charged on the restaurant's own machine, which the till only records. */
  CARD_MACHINE,
  /** Grubhub, where the guest ordered and paid. It pays the restaurant (KAN-460). */
  GRUBHUB,
  /** DoorDash, as with {@link #GRUBHUB}. */
  DOORDASH,
  /** Uber Eats, as with {@link #GRUBHUB}. */
  UBER_EATS,
  /** Whoever stands behind a way to pay that the location's managers added (KAN-461). */
  CUSTOM_TENDER,
  /** The restaurant, which got the money when it sold the gift card (KAN-500). */
  GIFT_CARD,
  /**
   * The location's own Stripe account, for a card that the guest held to a reader at the till
   * (KAN-374).
   */
  CARD_READER;

  /**
   * Whether a delivery service collected the money from the guest, so it gives it back too.
   *
   * @return true for Grubhub, DoorDash and Uber Eats
   */
  public boolean isDeliveryService() {
    return switch (this) {
      case GRUBHUB, DOORDASH, UBER_EATS -> true;
      case STRIPE, CASH, CARD_MACHINE, CUSTOM_TENDER, GIFT_CARD, CARD_READER -> false;
    };
  }

  /**
   * Whether Stripe charged the card, so Stripe also sends the money back to it.
   *
   * @return true for a card entered online or held to a reader
   */
  public boolean isThroughStripe() {
    return this == STRIPE || this == CARD_READER;
  }
}

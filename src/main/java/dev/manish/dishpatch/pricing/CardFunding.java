package dev.manish.dishpatch.pricing;

import java.util.Locale;

/**
 * How a card is funded, as the card network reports it to Stripe (KAN-238). Only credit cards may
 * carry a credit card surcharge; card-network rules forbid it on debit and prepaid cards, including
 * a wallet such as Apple Pay or Google Pay holding one, and an unknown funding type gets none.
 */
public enum CardFunding {
  /** A credit card, the only kind a surcharge may apply to. */
  CREDIT,
  /** A debit card. */
  DEBIT,
  /** A prepaid card. */
  PREPAID,
  /** The funding type is not known. */
  UNKNOWN;

  /**
   * The funding type from Stripe's {@code card.funding} value.
   *
   * @param funding Stripe's value, such as {@code credit}, or null
   * @return the funding type, {@link #UNKNOWN} for anything else
   */
  public static CardFunding fromStripe(String funding) {
    if (funding == null) {
      return UNKNOWN;
    }
    return switch (funding.toLowerCase(Locale.ROOT)) {
      case "credit" -> CREDIT;
      case "debit" -> DEBIT;
      case "prepaid" -> PREPAID;
      default -> UNKNOWN;
    };
  }

  /**
   * Whether a credit card surcharge may apply.
   *
   * @return {@code true} for credit cards only
   */
  public boolean surchargeable() {
    return this == CREDIT;
  }
}

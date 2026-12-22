package dev.manish.dishpatch.pricing;

/**
 * Who pays the fees on an online card order (Stripe Connect plan, product owner Dec 21). Only a
 * Dishpatch operator chooses it per location; each order keeps the choice it was placed with.
 */
public enum FeePayer {

  /** Option 1: the restaurant absorbs the Dishpatch fee and the card processing fee. */
  RESTAURANT,

  /**
   * Option 2, the default: the customer pays the Dishpatch fee as the service fee, and the
   * restaurant absorbs card processing.
   */
  CUSTOMER_PLATFORM_FEE,

  /**
   * Option 3: the customer pays both through the service fee, grossed up so the restaurant keeps
   * the whole base total. Behind a platform flag; KAN-238 replaces the gross-up with a separate
   * credit card surcharge.
   */
  CUSTOMER_ALL
}

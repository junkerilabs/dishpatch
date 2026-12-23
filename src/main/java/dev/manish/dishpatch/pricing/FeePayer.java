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
   * Option 3, "customer pays service fee + credit card surcharge" (KAN-238): the customer pays the
   * Dishpatch fee as the service fee and, on credit cards only, a separate credit card surcharge.
   * The restaurant covers what is left of card processing, which is all of it on debit cards.
   * Behind a platform flag and the state and card-network rules.
   */
  CUSTOMER_SERVICE_FEE_AND_SURCHARGE
}

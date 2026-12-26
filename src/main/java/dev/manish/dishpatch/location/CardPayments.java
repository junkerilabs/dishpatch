package dev.manish.dishpatch.location;

import java.util.Optional;
import java.util.UUID;

/**
 * Whether a location can be paid by card now, as the storefront and checkout ask it (KAN-219). The
 * payment module implements it, so locations never depend on how card payments are taken.
 */
public interface CardPayments {

  /**
   * What a checkout page needs to collect a card for a location, read in the current tenant.
   *
   * @param locationId the location
   * @return the setup, or empty before the location's payment account is set up and while the
   *     account may not charge
   */
  Optional<CardSetup> setup(UUID locationId);

  /**
   * What Stripe.js starts with in the customer's browser (KAN-338). Stripe makes both values to be
   * public; neither can read or move money.
   *
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount Stripe's id for the location's connected account
   */
  record CardSetup(String publishableKey, String stripeAccount) {}
}

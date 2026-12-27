package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.CustomerEmailPreference;

/**
 * Which optional emails a customer gets.
 *
 * @param orderUpdates updates on an order after its confirmation (KAN-106)
 * @param marketingEmails the restaurant's offers and news (KAN-69)
 */
public record EmailChoices(boolean orderUpdates, boolean marketingEmails) {

  /** A customer who never chose: order updates on, offers off until they agree to them. */
  static final EmailChoices DEFAULT = new EmailChoices(true, false);

  static EmailChoices of(CustomerEmailPreference preference) {
    return new EmailChoices(preference.wantsOrderUpdates(), preference.wantsMarketingEmails());
  }
}

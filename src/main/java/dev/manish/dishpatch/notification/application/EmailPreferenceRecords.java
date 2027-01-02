package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.OfferConsent;
import dev.manish.dishpatch.notification.infrastructure.CustomerEmailPreferenceRepository;
import dev.manish.dishpatch.notification.infrastructure.OfferConsentRepository;
import dev.manish.dishpatch.notification.infrastructure.OfferStopLinkRepository;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * A customer's email choices in their account's export and deletion (KAN-69). Forgetting a yes or a
 * no to offers means no: nobody without a yes gets them (KAN-514).
 */
@Service
class EmailPreferenceRecords implements CustomerRecords {

  private final CustomerEmailPreferenceRepository preferences;
  private final OrderEmailSettings settings;
  private final OfferConsentRepository consents;
  private final OfferStopLinkRepository links;

  EmailPreferenceRecords(
      CustomerEmailPreferenceRepository preferences,
      OrderEmailSettings settings,
      OfferConsentRepository consents,
      OfferStopLinkRepository links) {
    this.preferences = preferences;
    this.settings = settings;
    this.consents = consents;
    this.links = links;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of(
        "emailPreferences",
        List.of(settings.choicesOf(customer.userId())),
        "offerConsents",
        consents.findByEmail(OfferConsent.normal(customer.email())).stream()
            .map(OfferChoice::of)
            .toList());
  }

  @Override
  public void erase(CustomerIdentity customer) {
    preferences.findByUserId(customer.userId()).ifPresent(preferences::delete);
    consents.findByEmail(OfferConsent.normal(customer.email())).ifPresent(consents::delete);
    links.forget(OfferConsent.normal(customer.email()));
  }

  /**
   * What the customer chose about offers, and when.
   *
   * @param agreed whether they want them
   * @param agreedAt when they last said yes
   * @param agreedVia where
   * @param stoppedAt when they last said no
   */
  record OfferChoice(
      boolean agreed, Instant agreedAt, OfferConsent.Place agreedVia, @Nullable Instant stoppedAt) {

    static OfferChoice of(OfferConsent consent) {
      return new OfferChoice(
          consent.isAgreed(),
          consent.getAgreedAt(),
          consent.getAgreedVia(),
          consent.getStoppedAt().orElse(null));
    }
  }
}

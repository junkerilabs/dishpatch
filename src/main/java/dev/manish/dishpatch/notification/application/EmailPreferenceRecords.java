package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.infrastructure.CustomerEmailPreferenceRepository;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A customer's email choices in their account's export and deletion (KAN-69). */
@Service
class EmailPreferenceRecords implements CustomerRecords {

  private final CustomerEmailPreferenceRepository preferences;

  EmailPreferenceRecords(CustomerEmailPreferenceRepository preferences) {
    this.preferences = preferences;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of(
        "emailPreferences",
        List.of(
            preferences
                .findByUserId(customer.userId())
                .map(EmailChoices::of)
                .orElse(EmailChoices.DEFAULT)));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    preferences.findByUserId(customer.userId()).ifPresent(preferences::delete);
  }
}

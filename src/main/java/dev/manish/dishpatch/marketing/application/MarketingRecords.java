package dev.manish.dishpatch.marketing.application;

import dev.manish.dishpatch.marketing.infrastructure.GuestSends;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A customer's automatic emails in their account's export and deletion (KAN-69, KAN-515). */
@Service
class MarketingRecords implements CustomerRecords {

  private final GuestSends sends;

  MarketingRecords(GuestSends sends) {
    this.sends = sends;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of("automaticEmails", sends.of(customer.email().toLowerCase(Locale.ROOT)));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    sends.forget(customer.email().toLowerCase(Locale.ROOT), customer.erasedEmail());
  }
}

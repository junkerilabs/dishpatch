package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.infrastructure.CustomerMemberRows;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * A customer's loyalty membership in their account's export and deletion (KAN-69). The points
 * ledger is a financial record and stays; it names the member by id only.
 */
@Service
class LoyaltyCustomerRecords implements CustomerRecords {

  private final CustomerMemberRows rows;

  LoyaltyCustomerRecords(CustomerMemberRows rows) {
    this.rows = rows;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of(
        "loyaltyMembership", rows.membership(customer.userId()),
        "loyaltyPoints", rows.points(customer.userId()));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    rows.erase(customer.userId());
  }
}

package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.infrastructure.ArchivedRecordRows;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A customer's archived orders in their account's export and deletion (KAN-69, KAN-188). */
@Service
class ArchivedCustomerRecords implements CustomerRecords {

  /** The most archived orders one export holds, newest first; it is built in memory. */
  static final int MAX_ORDERS = 2_000;

  private final ArchivedRecordRows rows;

  ArchivedCustomerRecords(ArchivedRecordRows rows) {
    this.rows = rows;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of("archivedOrders", rows.ordersOf(customer, MAX_ORDERS));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    rows.erase(customer);
  }
}

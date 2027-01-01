package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderDeliveries;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.infrastructure.CustomerOrderRows;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/**
 * A customer's orders in their account's export and deletion (KAN-69), those they placed as a guest
 * with the same email included, and what the restaurant keeps about calls from their numbers.
 */
@Service
class OrderCustomerRecords implements CustomerRecords {

  /**
   * The most orders one export holds, newest first. It is built in memory, and one person's orders
   * at one restaurant don't get near this; stream the export if that ever changes.
   */
  static final int MAX_ORDERS = 2_000;

  private final OrderRepository orders;
  private final CustomerOrderRows rows;
  private final OrderDeliveries deliveries;
  private final PhoneCalls calls;

  OrderCustomerRecords(
      OrderRepository orders,
      CustomerOrderRows rows,
      OrderDeliveries deliveries,
      PhoneCalls calls) {
    this.orders = orders;
    this.rows = rows;
    this.deliveries = deliveries;
    this.calls = calls;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of(
        "orders",
        orders.findByCustomer(customer.userId(), customer.email(), Limit.of(MAX_ORDERS)).stream()
            .map(OrderViews::view)
            .toList(),
        "phoneNotes",
        calls.notesAbout(customer.email()));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    if (rows.hasOpenOrder(customer)) {
      throw new DomainException(
          OrderErrorCode.CUSTOMER_HAS_OPEN_ORDER,
          "An order is still open. Delete the account once it is finished or cancelled.");
    }
    deliveries.removeTracking(rows.deliveries(customer));
    // Before the orders, which are what says that a phone number is theirs.
    calls.forget(customer.email());
    rows.erase(customer);
  }
}

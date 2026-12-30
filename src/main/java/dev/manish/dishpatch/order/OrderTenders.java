package dev.manish.dishpatch.order;

import java.util.List;
import java.util.UUID;

/**
 * Reads what tills took for an order and gave back on it (KAN-375). The payment module implements
 * it, so orders never depend on how they are paid.
 */
public interface OrderTenders {

  /**
   * An order's tenders, read in the current tenant.
   *
   * @param orderId the order
   * @return the tenders, oldest first; none for an order paid online or not paid at a till
   */
  List<OrderTender> find(UUID orderId);
}

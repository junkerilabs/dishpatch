package dev.manish.dishpatch.order;

import java.util.Optional;
import java.util.UUID;

/** Reads orders for the payment module (KAN-111). */
public interface PayableOrders {

  /**
   * An order in the current tenant.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<PayableOrder> find(UUID orderId);
}

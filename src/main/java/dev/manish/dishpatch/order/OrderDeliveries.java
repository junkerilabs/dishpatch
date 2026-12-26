package dev.manish.dishpatch.order;

import java.util.Optional;
import java.util.UUID;

/**
 * Reads the delivery a provider's driver makes for an order (KAN-150). The delivery module
 * implements it, so orders never depend on how they are delivered.
 */
public interface OrderDeliveries {

  /**
   * An order's delivery, read in the current tenant.
   *
   * @param orderId the order
   * @return the delivery, or empty for an order the restaurant delivers itself or that is picked up
   */
  Optional<OrderDelivery> find(UUID orderId);
}

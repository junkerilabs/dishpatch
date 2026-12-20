package dev.manish.dishpatch.order;

import java.util.Optional;
import java.util.UUID;

/** Reads orders for other modules, such as kitchen printing. */
public interface OrderLookup {

  /**
   * An order in the current tenant, with its lines.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<OrderView> find(UUID orderId);
}

package dev.manish.dishpatch.order;

import java.util.Optional;
import java.util.UUID;

/** Reads orders for other modules, such as kitchen printing and deliveries. */
public interface OrderLookup {

  /**
   * An order in the current tenant, with its lines.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<OrderView> find(UUID orderId);

  /**
   * The name of whoever an order in the current tenant is for: the guest's, or the signed-in
   * customer's.
   *
   * @param order the order
   * @return the name, or empty when the customer's account is gone or turned off
   */
  Optional<String> customerName(OrderView order);
}

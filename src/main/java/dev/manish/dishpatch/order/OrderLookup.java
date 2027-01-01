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
   * customer's, as staff see it.
   *
   * @param order the order
   * @return the name, or empty once the customer deleted their account
   */
  Optional<String> customerName(OrderView order);

  /**
   * How an order in the current tenant is paid, in words, as its receipt prints it.
   *
   * @param orderId the order
   * @return such as {@code online}, {@code cash on pickup} or {@code card at till}, or empty when
   *     the tenant has no such order
   */
  Optional<String> paymentMethod(UUID orderId);

  /**
   * How an order in the current tenant was paid at tills.
   *
   * @param orderId the order
   * @return its payments there, or empty when no till took anything for it
   */
  Optional<TillMoney> tillMoney(UUID orderId);
}

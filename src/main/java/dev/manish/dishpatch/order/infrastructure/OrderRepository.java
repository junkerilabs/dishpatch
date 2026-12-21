package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.Order;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's orders. Orders are never deleted. */
public interface OrderRepository extends Repository<Order, UUID>, OrderSearchRepository {

  /**
   * Saves a new or changed order with its lines.
   *
   * @param order the order
   * @return the saved order
   */
  Order save(Order order);

  /**
   * Saves an order and writes the change now.
   *
   * @param order the order
   * @return the saved order
   */
  Order saveAndFlush(Order order);

  /**
   * Whether a customer has placed any order before, which first-order coupons depend on.
   *
   * @param customerId the signed-in customer
   * @return true when the customer has an order
   */
  boolean existsByCustomerId(UUID customerId);

  /**
   * Finds an order with its lines in the same query.
   *
   * @param id the order id
   * @return the order, or empty when the tenant has no such order
   */
  @EntityGraph(attributePaths = "lines")
  Optional<Order> findById(UUID id);

  /**
   * Finds an order by its number at a location.
   *
   * @param locationId the location
   * @param orderNumber the order number
   * @return the order, or empty when there is none
   */
  Optional<Order> findByLocationIdAndOrderNumber(UUID locationId, String orderNumber);
}

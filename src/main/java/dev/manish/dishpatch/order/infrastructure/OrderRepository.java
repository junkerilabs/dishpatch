package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.Order;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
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

  /**
   * Online orders still waiting for their payment that were placed before a time, oldest first
   * (KAN-108). Uses the partial index on unpaid online orders.
   *
   * @param placedBefore only orders placed before this
   * @param limit the most to return
   * @return the orders, without their lines
   */
  @Query(
      """
      select o from CustomerOrder o
      where o.status = dev.manish.dishpatch.order.OrderStatus.PENDING
        and o.paymentMethod = dev.manish.dishpatch.order.domain.PaymentMethod.ONLINE
        and o.paymentStatus in (
          dev.manish.dishpatch.order.domain.PaymentStatus.PENDING,
          dev.manish.dishpatch.order.domain.PaymentStatus.FAILED)
        and o.placedAt < :placedBefore
      order by o.placedAt, o.id
      """)
  List<Order> findAwaitingPaymentPlacedBefore(Instant placedBefore, Limit limit);

   * Finds a guest's newest order with a number (KAN-208). Numbers repeat across locations, so the
   * guest's email decides between them.
   *
   * @param orderNumber the order number
   * @param guestEmail the guest's email, in lower case as orders store it
   * @return the order with its lines, or empty when there is none
   */
  @EntityGraph(attributePaths = "lines")
  Optional<Order> findFirstByOrderNumberAndGuestEmailOrderByPlacedAtDesc(
      String orderNumber, String guestEmail);

  /**
   * Finds the guest order a lookup link opens (KAN-208).
   *
   * @param tokenHash the SHA-256 hash of the link's token
   * @return the order with its lines, or empty when no order has that link
   */
  @EntityGraph(attributePaths = "lines")
  Optional<Order> findByGuestLookupTokenHash(String tokenHash);

  /**
   * Sets the link hash of a guest's order (KAN-208), replacing the one before. It leaves the
   * order's version alone: issuing a link from an email task must not conflict with a status change
   * in flight, or make the version staff send in If-Match stale.
   *
   * @param orderId the order
   * @param tokenHash the SHA-256 hash of the link's token
   * @return 1 when the tenant has that guest order, otherwise 0
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update CustomerOrder o set o.guestLookupTokenHash = :tokenHash
      where o.id = :orderId and o.customerId is null
      """)
  int allowGuestLookup(UUID orderId, String tokenHash);
}

package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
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
   * Whether a customer has placed any order before, which first-order coupons depend on.
   *
   * @param customerId the signed-in customer
   * @return true when the customer has an order
   */
  boolean existsByCustomerId(UUID customerId);

  /**
   * Whether staff ever took an order on one of some tills.
   *
   * @param deviceIds the tills
   * @param channel {@link OrderChannel#TILL}
   * @return true when one did
   */
  boolean existsByDeviceIdInAndChannel(Collection<UUID> deviceIds, OrderChannel channel);

  /**
   * Whether a table has another order that is in one of some states.
   *
   * @param tableId the table
   * @param statuses the states
   * @param id the order that does not count
   * @return true when it has one
   */
  boolean existsByTableIdAndStatusInAndIdNot(
      UUID tableId, Collection<OrderStatus> statuses, UUID id);

  /**
   * Finds an order with its lines in the same query.
   *
   * @param id the order id
   * @return the order, or empty when the tenant has no such order
   */
  @EntityGraph(attributePaths = "lines")
  Optional<Order> findById(UUID id);

  /**
   * Finds an order and locks it until the transaction ends, so two tills that take money for it or
   * change it take turns.
   *
   * @param id the order id
   * @return the order, or empty when the tenant has no such order
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Order> findLockedById(UUID id);

  /**
   * Finds an order by its number at a location.
   *
   * @param locationId the location
   * @param orderNumber the order number
   * @return the order, or empty when there is none
   */
  Optional<Order> findByLocationIdAndOrderNumber(UUID locationId, String orderNumber);

  /**
   * Finds an order that a till took without a connection.
   *
   * @param locationId the location
   * @param tillOrderId the till's own id of the order
   * @return the order, or empty when it has not arrived
   */
  Optional<Order> findByLocationIdAndTakenOfflineTillOrderId(UUID locationId, UUID tillOrderId);

  /**
   * Finds the copy of an order that was made outside (KAN-436), with its lines.
   *
   * @param locationId the location
   * @param channel where it was made
   * @param externalId its id there
   * @return the copy, or empty when the order never came
   */
  @EntityGraph(attributePaths = "lines")
  Optional<Order> findByLocationIdAndChannelAndExternalId(
      UUID locationId, OrderChannel channel, String externalId);

  /**
   * Reads some orders, for a list whose ids another query chose.
   *
   * @param ids the orders
   * @return those the tenant has, in no particular order
   */
  @BoundedResult("a lookup by ids, which callers cap")
  List<Order> findByIdIn(Collection<UUID> ids);

  /**
   * The numbers of some orders, for lists that name many of them (KAN-319).
   *
   * @param ids the orders
   * @return the id and number of each order the tenant has
   */
  @BoundedResult("a lookup by ids, which callers cap")
  @Query("select o.id as id, o.orderNumber as orderNumber from CustomerOrder o where o.id in :ids")
  List<OrderNumber> findNumbersByIdIn(Collection<UUID> ids);

  /**
   * Online orders still waiting for their payment that were placed before a time, oldest first
   * (KAN-108). Uses the partial index on unpaid online orders.
   *
   * @param placedBefore only orders placed before this
   * @param holdingPlacedBefore for orders that hold a catering place or a coupon use, only those
   *     placed before this (KAN-329)
   * @param now only orders due for a check at this time (KAN-258)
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
        and (o.placedAt < :placedBefore
          or (o.placedAt < :holdingPlacedBefore
            and (o.cateringDate is not null or o.couponId is not null)))
        and (o.sweepNextCheckAt is null or o.sweepNextCheckAt <= :now)
      order by o.placedAt, o.id
      """)
  List<Order> findAwaitingPaymentPlacedBefore(
      Instant placedBefore, Instant holdingPlacedBefore, Instant now, Limit limit);

  /**
   * Orders for a later time that the kitchen has not started, the one wanted soonest first
   * (KAN-301), without online orders still waiting for their payment.
   *
   * @param everyLocation whether orders at every location are in scope, as for an owner
   * @param locationIds the locations in scope when not every one
   * @param afterTime start after orders wanted at this time
   * @param afterId with {@code afterTime}, the id of the last order the previous page showed
   * @param limit the most to return
   * @return the orders, without their lines
   */
  @Query(
      """
      select o from CustomerOrder o
      where o.requestedTime is not null
        and o.status in (
          dev.manish.dishpatch.order.OrderStatus.PENDING,
          dev.manish.dishpatch.order.OrderStatus.CONFIRMED)
        and not (
          o.paymentMethod = dev.manish.dishpatch.order.domain.PaymentMethod.ONLINE
          and o.paymentStatus in (
            dev.manish.dishpatch.order.domain.PaymentStatus.PENDING,
            dev.manish.dishpatch.order.domain.PaymentStatus.FAILED))
        and (:everyLocation = true or o.locationId in :locationIds)
        and (o.requestedTime > :afterTime
          or (o.requestedTime = :afterTime and o.id > :afterId))
      order by o.requestedTime, o.id
      """)
  List<Order> findUpcoming(
      boolean everyLocation, Set<UUID> locationIds, Instant afterTime, UUID afterId, Limit limit);

  /**
   * How many catering orders a location has for a date (KAN-304). A cancelled order gives its place
   * back; one still waiting for its card payment keeps it until it is paid or cancelled.
   *
   * @param locationId the location
   * @param cateringDate the date
   * @param status the status of the orders not to count
   * @return the count
   */
  long countByLocationIdAndCateringDateAndStatusNot(
      UUID locationId, LocalDate cateringDate, OrderStatus status);

  /**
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
   * A customer's orders with their account or as a guest with its email, newest first (KAN-69).
   *
   * @param customerId the account
   * @param email its email, in lower case as orders store it
   * @param limit the most to return
   * @return the orders; their lines come from batch reads
   */
  @Query(
      """
      select o from CustomerOrder o
      where o.customerId = :customerId or o.guestEmail = :email
      order by o.placedAt desc, o.id desc
      """)
  List<Order> findByCustomer(UUID customerId, String email, Limit limit);

  /**
   * Whether the tenant has this order and a guest placed it (KAN-208), so a lookup link may open
   * it.
   *
   * @param id the order id
   * @return true for a guest's order
   */
  boolean existsByIdAndCustomerIdIsNull(UUID id);

  /**
   * An order's id and number.
   *
   * @param id the order
   * @param orderNumber the number staff and the customer see
   */
  record OrderNumber(UUID id, String orderNumber) {}
}

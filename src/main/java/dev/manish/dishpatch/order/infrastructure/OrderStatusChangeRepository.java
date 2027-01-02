package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.repository.Repository;

/** Writes and reads orders' status history. Entries are never changed or deleted. */
public interface OrderStatusChangeRepository extends Repository<OrderStatusChange, UUID> {

  /**
   * Records a status change.
   *
   * @param change the entry
   * @return the saved entry
   */
  OrderStatusChange save(OrderStatusChange change);

  /**
   * An order's history, oldest first.
   *
   * @param orderId the order
   * @param limit the most entries to return
   * @return the entries
   */
  List<OrderStatusChange> findByOrderIdOrderByChangedAtAscIdAsc(UUID orderId, Limit limit);

  /**
   * An order's latest history, newest first, so a limit keeps the latest entries.
   *
   * @param orderId the order
   * @param limit the most entries to return
   * @return the entries
   */
  List<OrderStatusChange> findByOrderIdOrderByChangedAtDescIdDesc(UUID orderId, Limit limit);

  /**
   * Whether an order ever moved to a status.
   *
   * @param orderId the order
   * @param toStatus the status
   * @return whether its history has it
   */
  boolean existsByOrderIdAndToStatus(UUID orderId, OrderStatus toStatus);

  /**
   * Whether an order ever moved to one of some statuses.
   *
   * @param orderId the order
   * @param toStatuses the statuses
   * @return whether its history has one of them
   */
  boolean existsByOrderIdAndToStatusIn(UUID orderId, Collection<OrderStatus> toStatuses);
}

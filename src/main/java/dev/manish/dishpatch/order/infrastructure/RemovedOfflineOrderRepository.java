package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.RemovedOfflineOrder;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Offline orders that tills gave up, in the current tenant. Never changed. */
public interface RemovedOfflineOrderRepository extends Repository<RemovedOfflineOrder, UUID> {

  /**
   * Keeps one and writes it at once, so a repeated report fails here.
   *
   * @param order the order
   * @return the saved row
   */
  RemovedOfflineOrder saveAndFlush(RemovedOfflineOrder order);

  /**
   * Whether an order was reported already.
   *
   * @param tillOrderId the till's own id of the order
   * @return true when it was
   */
  boolean existsByTillOrderId(UUID tillOrderId);

  /**
   * What tills of a location took in some time and gave up later.
   *
   * @param locationId the location
   * @param from from here
   * @param to and before here
   * @return the orders, the first first
   */
  @BoundedResult("one row per order that one location's tills gave up of one day")
  @Query(
      """
      SELECT o FROM RemovedOfflineOrder o
       WHERE o.locationId = :locationId AND o.takenAt >= :from AND o.takenAt < :to
       ORDER BY o.takenAt, o.id
      """)
  List<RemovedOfflineOrder> findTaken(UUID locationId, Instant from, Instant to);
}

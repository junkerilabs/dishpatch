package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.TakenOffDish;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** What came off orders that the kitchen already had, in the current tenant. Never changed. */
public interface TakenOffDishRepository extends Repository<TakenOffDish, UUID> {

  /**
   * Keeps what came off.
   *
   * @param dish the dish
   * @return the saved row
   */
  TakenOffDish save(TakenOffDish dish);

  /**
   * What came off at a location in some time.
   *
   * @param locationId the location
   * @param from from here
   * @param to and before here
   * @return the dishes, the first first
   */
  @BoundedResult("one row per dish that staff took off in one location's day")
  @Query(
      """
      SELECT d FROM TakenOffDish d
       WHERE d.locationId = :locationId AND d.takenOffAt >= :from AND d.takenOffAt < :to
       ORDER BY d.takenOffAt, d.id
      """)
  List<TakenOffDish> findTakenOff(UUID locationId, Instant from, Instant to);
}

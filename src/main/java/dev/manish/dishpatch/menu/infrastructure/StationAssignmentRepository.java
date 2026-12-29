package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.StationAssignment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves which station makes what. */
public interface StationAssignmentRepository extends Repository<StationAssignment, UUID> {

  /**
   * Saves an assignment.
   *
   * @param assignment the assignment
   * @return the saved row
   */
  StationAssignment save(StationAssignment assignment);

  /**
   * Removes an assignment.
   *
   * @param assignment the assignment
   */
  void delete(StationAssignment assignment);

  /** Writes what was saved and removed now. */
  void flush();

  /**
   * What every station of a location makes.
   *
   * @param locationId the location
   * @return the assignments, in the order they were made
   */
  @BoundedResult("at most one row for each category and item of one menu")
  List<StationAssignment> findByLocationIdOrderByCreatedAtAscIdAsc(UUID locationId);

  /**
   * The assignments at a location that some items and categories have.
   *
   * @param locationId the location
   * @param itemIds the items
   * @param categoryIds their categories
   * @return the assignments
   */
  @Query(
      """
      select a from StationAssignment a
       where a.locationId = :locationId
         and (a.itemId in :itemIds or a.categoryId in :categoryIds)
      """)
  @BoundedResult("at most two rows for each line of one order")
  List<StationAssignment> findForItems(
      UUID locationId, Collection<UUID> itemIds, Collection<UUID> categoryIds);
}

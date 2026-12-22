package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.LocationCategoryAssignment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves which categories the current tenant's locations are in (KAN-160). */
public interface LocationCategoryAssignmentRepository
    extends Repository<LocationCategoryAssignment, UUID> {

  /**
   * Saves an assignment.
   *
   * @param assignment the assignment
   * @return the saved assignment
   */
  LocationCategoryAssignment save(LocationCategoryAssignment assignment);

  /**
   * A location's assignments.
   *
   * @param locationId the location
   * @return its assignments
   */
  @BoundedResult("a location is in at most LocationCategory.MAX_PER_LOCATION categories")
  List<LocationCategoryAssignment> findByLocationId(UUID locationId);

  /**
   * Removes an assignment.
   *
   * @param assignment the assignment
   */
  void delete(LocationCategoryAssignment assignment);

  /** Writes pending changes now, so removed rows are gone before new ones are inserted. */
  void flush();
}

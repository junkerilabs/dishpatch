package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.DiningCourse;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the courses of each location. */
public interface DiningCourseRepository extends Repository<DiningCourse, UUID> {

  /**
   * Saves a course and writes it now.
   *
   * @param course the course
   * @return the saved row
   */
  DiningCourse saveAndFlush(DiningCourse course);

  /**
   * The courses a location has now, in order.
   *
   * @param locationId the location
   * @return the courses that were not removed
   */
  @BoundedResult("a location has at most 15 courses")
  List<DiningCourse> findByLocationIdAndArchivedAtIsNullOrderBySortOrderAsc(UUID locationId);

  /**
   * Some courses, also removed ones.
   *
   * @param locationId their location
   * @param ids the courses
   * @return those that the location has or had
   */
  @BoundedResult("at most the courses of one order's lines")
  List<DiningCourse> findByLocationIdAndIdIn(UUID locationId, Collection<UUID> ids);
}

package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.CourseCategory;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves which course each category is served with. */
public interface CourseCategoryRepository extends Repository<CourseCategory, UUID> {

  /**
   * Saves a row.
   *
   * @param row the row
   * @return the saved row
   */
  CourseCategory save(CourseCategory row);

  /**
   * Removes a row.
   *
   * @param row the row
   */
  void delete(CourseCategory row);

  /** Writes what was saved and removed now. */
  void flush();

  /**
   * The categories of every course of a location.
   *
   * @param locationId the location
   * @return the rows, in the order they were made
   */
  @BoundedResult("at most one row for each category of one menu")
  List<CourseCategory> findByLocationIdOrderByCreatedAtAscIdAsc(UUID locationId);
}

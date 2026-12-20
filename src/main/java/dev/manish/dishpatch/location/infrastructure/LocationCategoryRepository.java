package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.LocationCategory;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the platform's location categories (KAN-160). */
public interface LocationCategoryRepository extends Repository<LocationCategory, UUID> {

  /**
   * Saves a new or changed category and writes it now, so a taken name fails here.
   *
   * @param category the category
   * @return the saved category with its new version
   */
  LocationCategory saveAndFlush(LocationCategory category);

  /**
   * Saves a changed category, written with the transaction.
   *
   * @param category the category
   * @return the saved category
   */
  LocationCategory save(LocationCategory category);

  /**
   * One category.
   *
   * @param id the category id
   * @return the category, or empty when there is none
   */
  Optional<LocationCategory> findById(UUID id);

  /**
   * Every category, archived ones included, in list order.
   *
   * @return the categories
   */
  @BoundedResult("the platform has at most LocationCategory.MAX_CATEGORIES categories")
  List<LocationCategory> findAllByOrderByPositionAscNameAsc();

  /**
   * The categories in use, in list order.
   *
   * @return the categories not archived
   */
  @BoundedResult("the platform has at most LocationCategory.MAX_CATEGORIES categories")
  List<LocationCategory> findByArchivedAtIsNullOrderByPositionAscNameAsc();

  /**
   * Some categories by id.
   *
   * @param ids the ids
   * @return the categories found, in no set order
   */
  @BoundedResult("callers pass at most LocationCategory.MAX_PER_LOCATION ids")
  List<LocationCategory> findByIdIn(Collection<UUID> ids);

  /**
   * How many categories there are, archived ones included.
   *
   * @return the count
   */
  long count();
}

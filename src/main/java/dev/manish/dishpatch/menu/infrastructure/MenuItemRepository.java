package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's menu rows of this kind, archived ones included. */
public interface MenuItemRepository extends Repository<MenuItem, UUID> {

  /**
   * Saves a new or changed row.
   *
   * @param row the row
   * @return the saved row
   */
  MenuItem save(MenuItem row);

  /**
   * Saves a row and writes the change now, so the returned row carries its new version.
   *
   * @param row the row
   * @return the saved row
   */
  MenuItem saveAndFlush(MenuItem row);

  /**
   * Finds a row of the current tenant.
   *
   * @param id the id
   * @return the row, or empty when the tenant has no such row
   */
  Optional<MenuItem> findById(UUID id);

  /**
   * A category's items, active ones by position and then archived ones by name.
   *
   * @param categoryId the category
   * @return the items
   */
  @BoundedResult("a menu category holds tens of items")
  List<MenuItem> findByCategoryIdOrderBySortOrderAscNameAsc(UUID categoryId);

  /** Writes pending changes now, so the deferred position constraint is checked before commit. */
  void flush();

  /**
   * Counts the rows of one location's menu that are not archived, for the menu caps (KAN-267).
   *
   * @param locationId the location
   * @return the count
   */
  long countByLocationIdAndArchivedAtIsNull(UUID locationId);

  /**
   * Counts the brand-wide rows that are not archived, for the menu caps (KAN-267).
   *
   * @return the count
   */
  long countByLocationIdIsNullAndArchivedAtIsNull();

  /**
   * The active items a location's storefront may show, the brand-wide ones and the location's own,
   * with the modifier groups they offer loaded in the same query.
   *
   * @param locationId the location
   * @return the items, by category and position
   */
  @Query(
      """
      select i from MenuItem i left join fetch i.modifierGroups
       where (i.locationId is null or i.locationId = :locationId) and i.archivedAt is null
       order by i.categoryId, i.sortOrder
      """)
  @BoundedResult("a menu has at most a few hundred items")
  List<MenuItem> findShownAt(UUID locationId);
}

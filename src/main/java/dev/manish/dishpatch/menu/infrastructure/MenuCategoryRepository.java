package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's menu rows of this kind, archived ones included. */
public interface MenuCategoryRepository extends Repository<MenuCategory, UUID> {

  /**
   * Saves a new or changed row.
   *
   * @param row the row
   * @return the saved row
   */
  MenuCategory save(MenuCategory row);

  /**
   * Saves a row and writes the change now, so the returned row carries its new version.
   *
   * @param row the row
   * @return the saved row
   */
  MenuCategory saveAndFlush(MenuCategory row);

  /**
   * Finds a row of the current tenant.
   *
   * @param id the id
   * @return the row, or empty when the tenant has no such row
   */
  Optional<MenuCategory> findById(UUID id);

  /**
   * A location's own categories, active ones by position and then archived ones by name.
   *
   * @param locationId the location
   * @return the categories
   */
  @BoundedResult("a location's own menu has tens of categories")
  List<MenuCategory> findByLocationIdOrderBySortOrderAscNameAsc(UUID locationId);

  /**
   * The brand-wide categories every location shows, active ones by position and then archived ones
   * by name.
   *
   * @return the categories
   */
  @BoundedResult("a brand's shared menu has tens of categories")
  List<MenuCategory> findByLocationIdIsNullOrderBySortOrderAscNameAsc();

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
   * The active categories a location's storefront shows: the brand-wide ones by position, then the
   * location's own by position.
   *
   * @param locationId the location
   * @return the categories
   */
  @Query(
      """
      select c from MenuCategory c
       where (c.locationId is null or c.locationId = :locationId) and c.archivedAt is null
       order by c.locationId nulls first, c.sortOrder
      """)
  @BoundedResult("a menu has tens of categories")
  List<MenuCategory> findShownAt(UUID locationId);

  /**
   * Counts how many of some categories are on a location's menu, the brand's shared ones included
   * and whether or not they are archived.
   *
   * @param locationId the location
   * @param ids the categories
   * @return how many of them the location has
   */
  @Query(
      """
      select count(m) from MenuCategory m
       where (m.locationId is null or m.locationId = :locationId) and m.id in :ids
      """)
  long countAt(UUID locationId, Collection<UUID> ids);
}

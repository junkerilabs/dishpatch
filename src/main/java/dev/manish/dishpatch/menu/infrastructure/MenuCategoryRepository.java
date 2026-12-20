package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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
}

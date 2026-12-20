package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.MenuCategory;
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
}

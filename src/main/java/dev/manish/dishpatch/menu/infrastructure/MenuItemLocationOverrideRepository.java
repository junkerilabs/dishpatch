package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's per-location item overrides. */
public interface MenuItemLocationOverrideRepository
    extends Repository<MenuItemLocationOverride, UUID> {

  /**
   * Saves a new or changed override.
   *
   * @param override the override
   * @return the saved override
   */
  MenuItemLocationOverride save(MenuItemLocationOverride override);

  /**
   * Saves an override and writes the change now.
   *
   * @param override the override
   * @return the saved override
   */
  MenuItemLocationOverride saveAndFlush(MenuItemLocationOverride override);

  /**
   * Finds a location's override for an item.
   *
   * @param itemId the item
   * @param locationId the location
   * @return the override, or empty when the location uses the item's own values
   */
  Optional<MenuItemLocationOverride> findByItemIdAndLocationId(UUID itemId, UUID locationId);

  /**
   * Removes an override, so the location uses the item's own values again.
   *
   * @param override the override
   */
  void delete(MenuItemLocationOverride override);
}

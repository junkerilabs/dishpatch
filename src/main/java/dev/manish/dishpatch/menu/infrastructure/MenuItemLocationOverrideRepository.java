package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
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

  /**
   * The locations' own prices and availability for a shared item.
   *
   * @param itemId the item
   * @return the overrides, by location
   */
  @BoundedResult("one row per location, and a restaurant has a handful of locations")
  List<MenuItemLocationOverride> findByItemIdOrderByLocationId(UUID itemId);

  /**
   * A location's own prices and availability for the shared items.
   *
   * @param locationId the location
   * @return the overrides
   */
  @BoundedResult("at most one row per shared item, and a menu has a few hundred")
  List<MenuItemLocationOverride> findByLocationId(UUID locationId);
}

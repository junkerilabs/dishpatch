package dev.manish.dishpatch.menu;

import java.util.Optional;
import java.util.UUID;

/**
 * Published inside the transaction of every menu change (KAN-87), so a cache of the public menu
 * (KAN-86) can drop what it holds.
 *
 * @param locationId the location whose own menu changed, or empty for the brand-wide menu, which
 *     every location shows
 */
public record MenuChanged(Optional<UUID> locationId) {

  /**
   * A change to a location's own menu, or to the brand-wide one.
   *
   * @param locationId the location, or {@code null} for the brand-wide menu
   * @return the event
   */
  public static MenuChanged at(UUID locationId) {
    // skipcq: JAVA-W1035 a record with one field, not a class of static members
    return new MenuChanged(Optional.ofNullable(locationId));
  }
}

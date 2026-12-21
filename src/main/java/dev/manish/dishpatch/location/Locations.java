package dev.manish.dishpatch.location;

import java.util.UUID;

/** What other modules may ask the location module. */
public interface Locations {

  /**
   * Whether the current tenant has this location and has not archived it.
   *
   * @param locationId the location
   * @return whether it exists and is active
   */
  boolean isActive(UUID locationId);
}

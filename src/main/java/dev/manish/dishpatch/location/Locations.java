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

  /**
   * Whether the current tenant has this location, archived or not, for history that outlives it.
   *
   * @param locationId the location
   * @return whether it exists
   */
  boolean exists(UUID locationId);

  /**
   * Whether an active location takes catering orders (KAN-302).
   *
   * @param locationId the location
   * @return false when it is unknown or archived, or catering is off
   */
  boolean offersCatering(UUID locationId);
}

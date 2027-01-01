package dev.manish.dishpatch.location;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** When a location's doors are open, for modules that act by the restaurant's day. */
public interface LocationHours {

  /**
   * Since when a location has been open without a break.
   *
   * @param locationId the location
   * @param at the moment to look at
   * @return when it opened, or empty when it is closed then, closed early, unknown or archived
   */
  Optional<Instant> openSince(UUID locationId, Instant at);
}

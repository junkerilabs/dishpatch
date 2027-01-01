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

  /**
   * When a location last closed for the day, or for the hours between lunch and dinner.
   *
   * @param locationId the location
   * @param at the moment to look back from
   * @return the closing, or empty when there was none since the day before, as at a location that
   *     never closes, or it is unknown or archived
   */
  Optional<Instant> lastClosing(UUID locationId, Instant at);
}

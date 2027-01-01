package dev.manish.dishpatch.notification.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Something a person on the team wants to hear about at a location (KAN-371).
 *
 * @param locationId the location
 * @param event what they want to hear about there
 */
public record StaffChoice(UUID locationId, StaffEvent event) {

  /** Requires both. */
  public StaffChoice {
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(event, "event");
  }
}

package dev.manish.dishpatch.order;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A restaurant worker acting on orders, with the locations they may act at. Owners act at every
 * location; staff and managers only at their own (BR-007). The caller builds it from the signed-in
 * user and the locations they are assigned to.
 *
 * @param userId the worker
 * @param everyLocation whether they act at every location, as an owner does
 * @param locationIds the locations they act at when not every one
 */
public record StaffMember(UUID userId, boolean everyLocation, Set<UUID> locationIds) {

  /**
   * Checks the parts and keeps a copy of the locations.
   *
   * @throws NullPointerException if the user or the locations are null
   */
  public StaffMember {
    Objects.requireNonNull(userId, "userId");
    locationIds = Set.copyOf(locationIds);
  }

  /**
   * An owner, who acts at every location.
   *
   * @param userId the owner
   * @return the worker
   */
  public static StaffMember owner(UUID userId) {
    return new StaffMember(userId, true, Set.of());
  }

  /**
   * A staff member or manager who acts at the given locations.
   *
   * @param userId the worker
   * @param locationIds their locations
   * @return the worker
   */
  public static StaffMember at(UUID userId, Set<UUID> locationIds) {
    return new StaffMember(userId, false, locationIds);
  }

  /**
   * Whether the worker may act on orders at a location.
   *
   * @param locationId the order's location
   * @return true for an owner or one of their locations
   */
  public boolean worksAt(UUID locationId) {
    return everyLocation || locationIds.contains(locationId);
  }
}

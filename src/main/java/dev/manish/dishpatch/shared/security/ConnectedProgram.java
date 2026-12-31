package dev.manish.dishpatch.shared.security;

import java.util.Objects;
import java.util.UUID;

/**
 * An outside program that calls for the person who let it in (KAN-396), as looked up for this call.
 * It sees what they see: an owner's program every location, a manager's only theirs.
 *
 * @param connectionId what the person approved, which they or an owner can take back
 * @param tenantId the restaurant, from the program's token and nowhere else
 * @param userId the person
 * @param byOwner whether they are an owner, not a manager
 */
public record ConnectedProgram(UUID connectionId, UUID tenantId, UUID userId, boolean byOwner) {

  /** Requires every part. */
  public ConnectedProgram {
    Objects.requireNonNull(connectionId, "connectionId");
    Objects.requireNonNull(tenantId, "tenantId");
    Objects.requireNonNull(userId, "userId");
  }

  /**
   * The person the program acts for.
   *
   * @param managedLocations reads a manager's locations
   * @return the person, with the locations they may read now
   */
  public StaffMember person(ManagedLocations managedLocations) {
    return byOwner
        ? StaffMember.owner(userId)
        : StaffMember.managerAt(userId, managedLocations.of(userId));
  }
}

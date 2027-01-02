package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Who may act on whom among a restaurant's people, for every use case that manages them. */
final class StaffGuards {

  private final UserRepository users;
  private final ManagedLocations managedLocations;

  /**
   * Creates the guards.
   *
   * @param users the user table
   * @param managedLocations reads the locations a manager, and the person they act on, work at
   */
  StaffGuards(UserRepository users, ManagedLocations managedLocations) {
    this.users = users;
    this.managedLocations = managedLocations;
  }

  /**
   * The caller's staff role as the database has it now, refusing anyone below an active manager.
   */
  Role callerRole(UUID callerId) {
    return users
        .findWithRolesById(callerId)
        .filter(caller -> caller.getStatus() == UserStatus.ACTIVE)
        .flatMap(User::getStaffRole)
        .filter(role -> role.covers(Role.MANAGER))
        .orElseThrow(() -> notAllowed("Only active owners and managers manage users"));
  }

  /** Refuses anyone who isn't an active owner now. */
  void requireOwner(UUID callerId) {
    if (callerRole(callerId) != Role.OWNER) {
      throw notAllowed("Only an owner does this");
    }
  }

  /**
   * Hides from a manager a customer, and a person who works only at other locations, as if there
   * were no such user.
   */
  void requireVisible(UUID callerId, Role callerRole, User user) {
    if (callerRole == Role.OWNER) {
      return;
    }
    Role role = user.getStaffRole().orElseThrow(() -> noUser(user.getId()));
    if (role == Role.OWNER) {
      return;
    }
    Set<UUID> theirs = managedLocations.of(user.getId());
    if (!theirs.isEmpty() && Collections.disjoint(theirs, managedLocations.of(callerId))) {
      throw noUser(user.getId());
    }
  }

  /** Refuses a manager's change to someone who also works where the manager does not. */
  void requireChangeable(UUID callerId, Role callerRole, User user) {
    requireVisible(callerId, callerRole, user);
    if (callerRole != Role.OWNER
        && !managedLocations.of(callerId).containsAll(managedLocations.of(user.getId()))) {
      throw new DomainException(
          LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
          "This person also works at a location you do not; an owner can change them");
    }
  }

  static void requireNotSelf(UUID callerId, UUID id) {
    if (callerId.equals(id)) {
      throw notAllowed("Nobody changes their own role or status");
    }
  }

  /** Owners give any staff role; a manager, only the staff role. */
  static void requireMayGive(Role callerRole, Role role) {
    if (!role.isStaff() || (callerRole != Role.OWNER && role != Role.STAFF)) {
      throw notAllowed("A %s cannot give the role %s".formatted(callerRole, role));
    }
  }

  /** Refuses anyone who isn't staff, or who ranks as high as the caller. */
  static void requireBelow(User user, Role callerRole) {
    if (user.getStaffRole().filter(role -> !role.covers(callerRole)).isEmpty()) {
      throw notAllowed("A %s changes this for people below them only".formatted(callerRole));
    }
  }

  static void requireWithin(User user, Role callerRole) {
    Optional<Role> target = user.getStaffRole();
    if (target.isPresent() && !callerRole.covers(target.get())) {
      throw notAllowed("A %s cannot change a %s".formatted(callerRole, target.get()));
    }
  }

  User load(UUID id) {
    return users.findWithRolesById(id).orElseThrow(() -> noUser(id));
  }

  private static DomainException noUser(UUID id) {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No user %s".formatted(id));
  }

  private static DomainException notAllowed(String detail) {
    return new DomainException(IdentityErrorCode.ROLE_CHANGE_NOT_ALLOWED, detail);
  }
}

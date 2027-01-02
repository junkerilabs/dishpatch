package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.PayAccess;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Decides who knows what people earn, and lets an owner allow it to a manager (KAN-513). */
@Service
public class PayAccessRules implements PayAccess {

  private final UserRepository users;
  private final ManagedLocations locations;
  private final StaffGuards guards;

  /**
   * Creates the service.
   *
   * @param users the user table
   * @param locations where each person works
   */
  PayAccessRules(UserRepository users, ManagedLocations locations) {
    this.users = users;
    this.locations = locations;
    this.guards = new StaffGuards(users, locations);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean seesPay(UUID userId) {
    return users
        .findWithRolesById(userId)
        .filter(user -> user.getStatus() == UserStatus.ACTIVE)
        .filter(User::seesPay)
        .isPresent();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean changesPayOf(UUID callerId, UUID personId) {
    Role callerRole = guards.callerRole(callerId);
    User person = guards.load(personId);
    if (person.getStaffRole().isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "Nobody of the team has this id");
    }
    guards.requireVisible(callerId, callerRole, person);
    Set<UUID> theirs = locations.of(personId);
    return callerRole == Role.OWNER
        || (isA(person, Role.STAFF)
            && !theirs.isEmpty()
            && locations.of(callerId).containsAll(theirs));
  }

  /**
   * Allows a manager to see and set what people earn, or ends it.
   *
   * @param callerId the signed-in owner
   * @param id the manager
   * @param allowed whether they may
   * @return the manager after the change
   * @throws DomainException with {@link IdentityErrorCode#ROLE_CHANGE_NOT_ALLOWED} for anyone but
   *     an owner, {@link IdentityErrorCode#PAY_ACCESS_FOR_MANAGERS} when the person is no manager,
   *     or {@code NOT_FOUND} when there is none
   */
  @Transactional
  public User allow(UUID callerId, UUID id, boolean allowed) {
    guards.requireOwner(callerId);
    User person = guards.load(id);
    if (!isA(person, Role.MANAGER)) {
      throw new DomainException(
          IdentityErrorCode.PAY_ACCESS_FOR_MANAGERS,
          "An owner always sees what people earn, and staff never do");
    }
    person.allowPay(allowed);
    return users.saveAndFlush(person);
  }

  private static boolean isA(User person, Role role) {
    return person.getStaffRole().filter(held -> held == role).isPresent();
  }
}

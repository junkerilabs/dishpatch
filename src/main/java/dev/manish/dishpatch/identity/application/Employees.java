package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Employees whom an owner or a manager adds with a name and a PIN, and no email (KAN-495). They
 * work on the restaurant's paired tills and have no password, so nothing else lets them in. They
 * are ordinary staff otherwise: {@link StaffManagement} lists, disables and invites them.
 */
public class Employees {

  private final UserRepository users;
  private final StaffLocations locations;
  private final StaffPins pins;
  private final PasswordResetTokenRepository links;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final Clock clock;
  private final StaffGuards guards;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param locations where each person works
   * @param pins saves the PINs
   * @param links ends an invitation link
   * @param passwordEncoder hashes the random password the account holds
   * @param events where audit events are published
   * @param clock the time source
   */
  Employees(
      UserRepository users,
      StaffLocations locations,
      StaffPins pins,
      PasswordResetTokenRepository links,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      Clock clock) {
    this.users = users;
    this.locations = locations;
    this.pins = pins;
    this.links = links;
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.clock = clock;
    this.guards = new StaffGuards(users, locations);
  }

  /**
   * Adds an employee who works at one location.
   *
   * @param callerId the signed-in owner, or a manager of the location
   * @param name the person's name
   * @param pin four to six digits
   * @param locationId where they work
   * @return the new employee
   * @throws DomainException with {@link IdentityErrorCode#PIN_NOT_ACCEPTED} when the PIN can't be
   *     used, {@link LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when a manager doesn't work at
   *     the location, or {@code NOT_FOUND} when there is no such location
   */
  public User add(UUID callerId, String name, String pin, UUID locationId) {
    // Takes a while on purpose, so it comes before the transaction.
    String unusable = passwordEncoder.encode(OpaqueTokens.generate());
    return pins.savingPin(() -> {
      if (guards.callerRole(callerId) != Role.OWNER
          && !locations.of(callerId).contains(locationId)) {
        throw new DomainException(
            LocationScopeErrorCode.LOCATION_NOT_ASSIGNED, "You don't work at this location");
      }
      User added = users.saveAndFlush(User.withoutEmail(unusable, name.strip()));
      events.publishEvent(AuditEvent.onUser("EMPLOYEE_ADDED", added.getId()));
      locations.assign(added.getId(), locationId);
      pins.set(added.getId(), pin);
      return added;
    });
  }

  /**
   * Changes the PIN of someone who ranks below the caller: an owner for managers and staff, a
   * manager for staff who work only at the manager's locations. Nobody sets an owner's, which
   * approves what a manager may not.
   *
   * @param callerId the signed-in owner or manager
   * @param id the person
   * @param pin four to six digits
   * @throws DomainException with {@link IdentityErrorCode#PIN_NOT_ACCEPTED} when the PIN can't be
   *     used, {@link IdentityErrorCode#ROLE_CHANGE_NOT_ALLOWED} or {@link
   *     LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when the person isn't theirs to change, or
   *     {@code NOT_FOUND} when there is none the caller may see
   */
  public void changePin(UUID callerId, UUID id, String pin) {
    pins.savingPin(() -> {
      Role callerRole = guards.callerRole(callerId);
      StaffGuards.requireNotSelf(callerId, id);
      User person = guards.load(id);
      guards.requireChangeable(callerId, callerRole, person);
      StaffGuards.requireBelow(person, callerRole);
      Set<UUID> theirs = locations.of(id);
      if (callerRole != Role.OWNER && theirs.isEmpty()) {
        throw new DomainException(
            LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
            "This person has no location yet; an owner gives them one");
      }
      pins.set(id, pin);
      return id;
    });
  }

  /**
   * Sets or removes the number that payroll knows a person by (KAN-512): an owner for everybody, a
   * manager for staff who work only at the manager's locations.
   *
   * @param callerId the signed-in owner or manager
   * @param id the person
   * @param number the number, or null to remove it
   * @return the person after the change
   * @throws DomainException with {@link IdentityErrorCode#EMPLOYEE_NUMBER_TAKEN} when somebody else
   *     has the number, with {@link IdentityErrorCode#ROLE_CHANGE_NOT_ALLOWED} or {@link
   *     LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when the person isn't theirs to change, or
   *     {@code NOT_FOUND} when there is no such person on the team
   */
  @Transactional
  public User changeNumber(UUID callerId, UUID id, @Nullable String number) {
    Role callerRole = guards.callerRole(callerId);
    User person = guards.load(id);
    guards.requireChangeable(callerId, callerRole, person);
    if (callerRole != Role.OWNER) {
      StaffGuards.requireBelow(person, callerRole);
    } else if (person.getStaffRole().isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "Nobody of the team has this id");
    }
    person.changeEmployeeNumber(number == null ? null : number.strip());
    return UniqueConstraints.save(
        () -> users.saveAndFlush(person),
        "uq_users_tenant_id_employee_number",
        () ->
            new DomainException(
                IdentityErrorCode.EMPLOYEE_NUMBER_TAKEN,
                "Somebody else of your team has this number, or had it before they left"));
  }

  /**
   * Keeps an invited person who works on the tills with a PIN when their invitation is withdrawn:
   * the link stops working and the address goes, and their hours stay.
   *
   * @param invited someone whose invitation is pending
   * @return whether they are kept; without a PIN they never worked here, and nothing changed
   */
  boolean keepWithoutEmail(User invited) {
    if (!pins.has(invited.getId())) {
      return false;
    }
    links.spendUnusedForUser(
        invited.getId(), PasswordResetTokenPurpose.INVITATION, clock.instant());
    invited.withdrawInvitation();
    users.saveAndFlush(invited);
    return true;
  }
}

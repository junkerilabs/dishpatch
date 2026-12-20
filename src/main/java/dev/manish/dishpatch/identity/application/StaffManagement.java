package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owners and managers manage the restaurant's users (KAN-70): list them, invite staff, change staff
 * roles, and disable or enable accounts.
 *
 * <p>The guard rails, in one place: the caller's own account is read from the database, never from
 * the access token, so a demotion counts at once. Nobody acts on their own account here. Nobody
 * gives a role above their own or acts on a user who ranks above them. The restaurant always keeps
 * one active owner. A role change or a disable ends the user's sessions (through {@link User}) and
 * is written to the audit log.
 */
public class StaffManagement {

  private static final String EMAIL_CONSTRAINT = "uq_users_tenant_id_email";

  private final UserRepository users;
  private final AccountEmails emails;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param emails schedules the invitation email
   * @param passwordEncoder hashes the random password an invited account starts with
   * @param events publishes audit events
   * @param clock the time source
   */
  public StaffManagement(
      UserRepository users,
      AccountEmails emails,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      Clock clock) {
    this.users = users;
    this.emails = emails;
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A page of the restaurant's users.
   *
   * @param search the filters
   * @param pageable the page, already checked against the sort allow-list
   * @return the users
   */
  @Transactional(readOnly = true)
  public Page<User> list(UserSearch search, Pageable pageable) {
    Page<User> page =
        users.search(search.role(), search.status(), search.pattern(), search.invited(), pageable);
    // Loads the roles inside the transaction, in one batch, for the response.
    page.forEach(User::getRoles);
    return page;
  }

  /**
   * One user.
   *
   * @param id the user id
   * @return the user with their roles
   * @throws DomainException with {@code NOT_FOUND} when there is none
   */
  @Transactional(readOnly = true)
  public User get(UUID id) {
    return load(id);
  }

  /**
   * Invites a person to the staff: creates their account with the role and emails them a link to
   * choose a password. Until then the account has a random password nobody knows.
   *
   * @param callerId the signed-in owner or manager
   * @param email the person's email
   * @param name the person's name
   * @param role staff, manager or owner, no higher than the caller's
   * @return the new user
   * @throws DomainException with {@code USER_ALREADY_EXISTS} when the email has an account, or
   *     {@code ROLE_CHANGE_NOT_ALLOWED} when the role is above the caller's
   */
  @Transactional
  public User invite(UUID callerId, String email, String name, Role role) {
    requireStaffRoleWithin(role, callerRole(callerId));
    return createInvitation(email, name, role);
  }

  /**
   * Invites a person on behalf of a platform operator, who may give any staff role, owner included,
   * such as a new restaurant's first owner (KAN-157).
   *
   * @param email the person's email
   * @param name the name people read
   * @param role staff, manager or owner
   * @return the invited user
   * @throws DomainException with {@code ACCESS_DENIED} for a role that is not a staff role, or
   *     {@code USER_ALREADY_EXISTS} for an email with an account
   */
  @Transactional
  public User inviteForPlatform(String email, String name, Role role) {
    requireStaffRoleWithin(role, Role.OWNER);
    return createInvitation(email, name, role);
  }

  /**
   * Sends a pending invitation again, with a new link; the old link stops working.
   *
   * @param id the invited user
   * @return the user
   * @throws DomainException with {@code INVITATION_NOT_PENDING} once they chose a password
   */
  @Transactional
  public User resendInvitation(UUID id) {
    User user = pendingInvitation(id);
    emails.scheduleInvitation(user.getId(), clock.instant());
    events.publishEvent(AuditEvent.onUser("USER_INVITATION_RESENT", user.getId()));
    return user;
  }

  /**
   * Withdraws a pending invitation; the account, never used, is removed with its link.
   *
   * @param id the invited user
   * @throws DomainException with {@code INVITATION_NOT_PENDING} once they chose a password
   */
  @Transactional
  public void revokeInvitation(UUID id) {
    User user = pendingInvitation(id);
    users.delete(user);
    events.publishEvent(AuditEvent.onUser("USER_INVITATION_REVOKED", id));
  }

  private User createInvitation(String email, String name, Role role) {
    String normalized = User.normalizeEmail(email);
    if (users.findByEmail(normalized).isPresent()) {
      throw alreadyExists();
    }
    String unusable = passwordEncoder.encode(OpaqueTokens.generate());
    User invited = new User(normalized, unusable, name.strip(), role);
    invited.markInvited(clock.instant());
    User saved =
        UniqueConstraints.save(
            () -> users.saveAndFlush(invited), EMAIL_CONSTRAINT, StaffManagement::alreadyExists);
    emails.scheduleInvitation(saved.getId(), clock.instant());
    events.publishEvent(AuditEvent.onUser("USER_INVITED", saved.getId()));
    return saved;
  }

  private User pendingInvitation(UUID id) {
    User user = load(id);
    if (user.getInvitedAt().isEmpty()) {
      throw new DomainException(
          IdentityErrorCode.INVITATION_NOT_PENDING, "The person already chose a password");
    }
    return user;
  }

  /**
   * Makes a user's staff role the given one. A customer's own account is kept as it is.
   *
   * @param callerId the signed-in owner or manager
   * @param id the user
   * @param role staff, manager or owner, no higher than the caller's
   * @return the user after the change
   * @throws DomainException with {@code ROLE_CHANGE_NOT_ALLOWED} or {@code LAST_OWNER}
   */
  @Transactional
  public User changeRole(UUID callerId, UUID id, Role role) {
    Role callerRole = callerRole(callerId);
    requireNotSelf(callerId, id);
    return applyRole(callerRole, id, role);
  }

  /**
   * Changes a user's staff role on behalf of a platform operator, with the same rules as for an
   * owner: staff roles only, and the restaurant keeps an active owner (KAN-157).
   *
   * @param id the user
   * @param role staff, manager or owner
   * @return the user
   */
  @Transactional
  public User changeRoleForPlatform(UUID id, Role role) {
    return applyRole(Role.OWNER, id, role);
  }

  private User applyRole(Role authority, UUID id, Role role) {
    requireStaffRoleWithin(role, authority);
    User user = load(id);
    requireWithin(user, authority);
    if (user.getStaffRole().filter(Role.OWNER::equals).isPresent() && role != Role.OWNER) {
      requireAnotherOwner(user);
    }
    user.changeStaffRole(role);
    return users.saveAndFlush(user);
  }

  /**
   * Disables or enables a user's account.
   *
   * @param callerId the signed-in owner or manager
   * @param id the user
   * @param status the new status
   * @return the user after the change
   * @throws DomainException with {@code ROLE_CHANGE_NOT_ALLOWED} or {@code LAST_OWNER}
   */
  @Transactional
  public User changeStatus(UUID callerId, UUID id, UserStatus status) {
    Role callerRole = callerRole(callerId);
    requireNotSelf(callerId, id);
    User user = load(id);
    requireWithin(user, callerRole);
    if (status == UserStatus.DISABLED) {
      if (user.getStaffRole().filter(Role.OWNER::equals).isPresent()) {
        requireAnotherOwner(user);
      }
      user.disable();
    } else {
      user.enable();
    }
    return users.saveAndFlush(user);
  }

  private Role callerRole(UUID callerId) {
    return users
        .findWithRolesById(callerId)
        .filter(caller -> caller.getStatus() == UserStatus.ACTIVE)
        .flatMap(User::getStaffRole)
        .orElseThrow(() -> notAllowed("Only active staff manage users"));
  }

  private static void requireNotSelf(UUID callerId, UUID id) {
    if (callerId.equals(id)) {
      throw notAllowed("Nobody changes their own role or status");
    }
  }

  private static void requireStaffRoleWithin(Role role, Role callerRole) {
    if (!role.isStaff() || !callerRole.covers(role)) {
      throw notAllowed("A " + callerRole + " cannot give the role " + role);
    }
  }

  private static void requireWithin(User user, Role callerRole) {
    Optional<Role> target = user.getStaffRole();
    if (target.isPresent() && !callerRole.covers(target.get())) {
      throw notAllowed("A " + callerRole + " cannot change a " + target.get());
    }
  }

  private void requireAnotherOwner(User owner) {
    if (owner.getStatus() == UserStatus.ACTIVE && users.countActiveOwners() <= 1) {
      throw new DomainException(
          IdentityErrorCode.LAST_OWNER, "The restaurant must keep at least one active owner");
    }
  }

  private User load(UUID id) {
    return users
        .findWithRolesById(id)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No user " + id));
  }

  private static DomainException notAllowed(String detail) {
    return new DomainException(IdentityErrorCode.ROLE_CHANGE_NOT_ALLOWED, detail);
  }

  private static DomainException alreadyExists() {
    return new DomainException(
        IdentityErrorCode.USER_ALREADY_EXISTS,
        "An account with this email exists; change its role instead");
  }
}

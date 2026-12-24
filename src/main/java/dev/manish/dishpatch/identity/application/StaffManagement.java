package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UnverifiedAccountRows;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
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
 * <p>The guard rails, in one place: every use case reads the caller's own account from the
 * database, never from the access token, and needs it active with a manager or owner role, so a
 * demotion or a disable counts at once. Nobody acts on their own account here. Nobody gives a role
 * above their own or acts on a user who ranks above them. The restaurant always keeps one active
 * owner, checked under a lock on the owners' rows so two owners cannot demote each other at the
 * same moment. A role change or a disable ends the user's sessions (through {@link User}) and is
 * written to the audit log.
 */
public class StaffManagement {

  private static final String EMAIL_CONSTRAINT = "uq_users_tenant_id_email";

  private final UserRepository users;
  private final InvitationLimits limits;
  private final AccountEmails emails;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final Clock clock;
  private final UnverifiedAccountRows unverifiedAccounts;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param invitations the invitation email caps
   * @param emails schedules the invitation email
   * @param passwordEncoder hashes the random password an invited account starts with
   * @param events publishes audit events
   * @param clock the time source
   */
  public StaffManagement(
      UserRepository users,
      InvitationProperties invitations,
      AccountEmails emails,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      Clock clock,
      UnverifiedAccountRows unverifiedAccounts) {
    this.users = users;
    this.limits = new InvitationLimits(invitations);
    this.emails = emails;
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.clock = clock;
    this.unverifiedAccounts = unverifiedAccounts;
  }

  /**
   * A page of the restaurant's users.
   *
   * @param callerId the signed-in owner or manager
   * @param search the filters
   * @param pageable the page, already checked against the sort allow-list
   * @return the users
   * @throws DomainException with {@code ROLE_CHANGE_NOT_ALLOWED} when the caller is no longer an
   *     active owner or manager
   */
  @Transactional(readOnly = true)
  public Page<User> list(UUID callerId, UserSearch search, Pageable pageable) {
    callerRole(callerId);
    return search(search, pageable);
  }

  /**
   * A page of the bound tenant's users, for a platform operator, who is not one of its staff.
   *
   * @param search the filters
   * @param pageable the page, already checked against the sort allow-list
   * @return the users
   */
  @Transactional(readOnly = true)
  public Page<User> listForPlatform(UserSearch search, Pageable pageable) {
    return search(search, pageable);
  }

  private Page<User> search(UserSearch search, Pageable pageable) {
    Page<User> page =
        users.search(search.role(), search.status(), search.pattern(), search.invited(), pageable);
    // Loads the roles inside the transaction, in one batch, for the response.
    page.forEach(User::getRoles);
    return page;
  }

  /**
   * One user.
   *
   * @param callerId the signed-in owner or manager
   * @param id the user id
   * @return the user with their roles
   * @throws DomainException with {@code NOT_FOUND} when there is none, or {@code
   *     ROLE_CHANGE_NOT_ALLOWED} when the caller is no longer an active owner or manager
   */
  @Transactional(readOnly = true)
  public User get(UUID callerId, UUID id) {
    callerRole(callerId);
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
   * @throws DomainException with {@code USER_ALREADY_EXISTS} when the email has an account with a
   *     confirmed address or staff access (an unconfirmed customer account is taken over, see
   *     {@link User#claimForInvitation}), or {@code ROLE_CHANGE_NOT_ALLOWED} when the role is above
   *     the caller's
   */
  @Transactional
  public User invite(UUID callerId, String email, String name, Role role) {
    requireStaffRoleWithin(role, callerRole(callerId));
    return createInvitation(email, name, role, false);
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
    return createInvitation(email, name, role, true);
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
    limits.takeResend(id);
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

  private User createInvitation(String email, String name, Role role, boolean byPlatform) {
    String normalized = User.normalizeEmail(email);
    Optional<User> existing = users.findByEmail(normalized);
    if (existing.isPresent()) {
      return claimUnverified(existing.get(), name, role);
    }
    limits.takeInvitation(TenantContext.require(), byPlatform);
    String unusable = passwordEncoder.encode(OpaqueTokens.generate());
    User invited = new User(normalized, unusable, name.strip(), role);
    invited.markInvited(clock.instant());
    User saved =
        UniqueConstraints.save(
            () -> users.saveAndFlush(invited), EMAIL_CONSTRAINT, StaffManagement::alreadyExists);
    emails.scheduleInvitation(saved.getId(), clock.instant());
    events.publishEvent(
        AuditEvent.onUser("USER_INVITED", saved.getId()).withDetail("Role: %s".formatted(role)));
    return saved;
  }

  /**
   * Invites the address of a customer account whose owner never confirmed it (KAN-241). Anyone
   * could have signed up with someone else's address, so the account is taken over for the invited
   * person: the old password stops working, its sessions end, and the invitation link goes to the
   * inbox. An account with a confirmed address, with staff access, or with orders, loyalty or saved
   * addresses of its own stays as it is, so nobody inherits another person's records.
   */
  private User claimUnverified(User existing, String name, Role role) {
    if (existing.getEmailVerifiedAt().isPresent()
        || existing.getStaffRole().isPresent()
        || existing.getStatus() != UserStatus.ACTIVE
        || unverifiedAccounts.hasCustomerData(existing.getId())) {
      throw alreadyExists();
    }
    existing.claimForInvitation(
        passwordEncoder.encode(OpaqueTokens.generate()), name.strip(), role, clock.instant());
    User saved = users.saveAndFlush(existing);
    emails.scheduleInvitation(saved.getId(), clock.instant());
    events.publishEvent(
        AuditEvent.onUser("USER_INVITED", saved.getId()).withDetail("Role: %s".formatted(role)));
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
   * @throws DomainException with {@code ROLE_CHANGE_NOT_ALLOWED}, {@code LAST_OWNER}, or {@code
   *     EMAIL_NOT_VERIFIED} when the user never confirmed their email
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
    if (!user.mayHoldStaffRole()) {
      throw new DomainException(
          IdentityErrorCode.STAFF_EMAIL_NOT_VERIFIED,
          "The person has not confirmed their email address; invite the address instead");
    }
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

  /**
   * The caller's staff role as the database has it now, refusing anyone below an active manager.
   */
  private Role callerRole(UUID callerId) {
    return users
        .findWithRolesById(callerId)
        .filter(caller -> caller.getStatus() == UserStatus.ACTIVE)
        .flatMap(User::getStaffRole)
        .filter(role -> role.covers(Role.MANAGER))
        .orElseThrow(() -> notAllowed("Only active owners and managers manage users"));
  }

  private static void requireNotSelf(UUID callerId, UUID id) {
    if (callerId.equals(id)) {
      throw notAllowed("Nobody changes their own role or status");
    }
  }

  private static void requireStaffRoleWithin(Role role, Role callerRole) {
    if (!role.isStaff() || !callerRole.covers(role)) {
      throw notAllowed("A %s cannot give the role %s".formatted(callerRole, role));
    }
  }

  private static void requireWithin(User user, Role callerRole) {
    Optional<Role> target = user.getStaffRole();
    if (target.isPresent() && !callerRole.covers(target.get())) {
      throw notAllowed("A %s cannot change a %s".formatted(callerRole, target.get()));
    }
  }

  /**
   * Refuses to demote or disable the last active owner. The active owners' rows are locked first,
   * so a second owner change waits for the first to commit; the count, a new statement after the
   * lock, then sees what the first one changed.
   */
  private void requireAnotherOwner(User owner) {
    if (owner.getStatus() != UserStatus.ACTIVE) {
      return;
    }
    users.lockActiveOwners();
    if (users.countActiveOwners() <= 1) {
      throw new DomainException(
          IdentityErrorCode.LAST_OWNER, "The restaurant must keep at least one active owner");
    }
  }

  private User load(UUID id) {
    return users
        .findWithRolesById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No user %s".formatted(id)));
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

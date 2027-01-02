package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.security.AuditEvent;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.OptimisticLock;
import org.springframework.data.domain.AfterDomainEventPublication;
import org.springframework.data.domain.DomainEvents;

/**
 * A person who signs in to one tenant: a customer or a member of staff. The same email in another
 * tenant is another user. An employee added with only a PIN has no email and signs in on the
 * restaurant's tills alone (KAN-495).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "users")
public class User extends TenantOwnedEntity {

  private String email;

  @Column(nullable = false)
  private String passwordHash;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private UserStatus status;

  private Instant emailVerifiedAt;

  private Instant invitedAt;

  private String phone;

  private String employeeNumber;

  // Kept apart from the roles, because most managers see hours and no pay.
  @Column(nullable = false)
  private boolean seesPay;

  private Instant deletedAt;

  // Changed only by the single-statement updates in SignInLockouts, never through the entity, so
  // saving a user loaded earlier cannot undo a count made since. Hibernate reads both columns.
  @Column(insertable = false, updatable = false)
  private int failedLoginCount; // skipcq: JAVA-E1065 read from the column by Hibernate

  @Column(insertable = false, updatable = false)
  private Instant lockedUntil; // skipcq: JAVA-E1065 read from the column by Hibernate

  @OneToMany(mappedBy = "user", cascade = CascadeType.ALL, orphanRemoval = true)
  // A page of users loads its roles in one query per page, not one per user.
  @BatchSize(size = 100)
  // Roles live in their own table, so without this a role change alone would not raise version.
  @OptimisticLock(excluded = false)
  private Set<UserRole> roles = new HashSet<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  // Rises on every access change, so access tokens issued before it are refused at once
  // (KAN-249) instead of living out their lifetime with the old roles.
  @Column(nullable = false)
  private long tokenVersion;

  // Published by Spring Data when the user is saved through UserRepository, then cleared.
  @Transient private final List<Object> domainEvents = new ArrayList<>();

  /** For Hibernate, which creates instances when it loads rows. */
  protected User() {}

  /**
   * A new, active user with an unverified email, in the current tenant.
   *
   * @param email the email address, in any case; it is stored normalized
   * @param passwordHash the encoded password, with its scheme prefix
   * @param name the name people read
   * @param role the user's first role
   */
  // The first role row keeps a reference to this user for Hibernate and reads nothing from it
  // before the constructor finishes.
  @SuppressWarnings("this-escape")
  public User(String email, String passwordHash, String name, Role role) {
    this(passwordHash, name, role);
    this.email = normalizeEmail(email);
  }

  @SuppressWarnings("this-escape")
  private User(String passwordHash, String name, Role role) {
    this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
    this.name = Objects.requireNonNull(name, "name");
    this.status = UserStatus.ACTIVE;
    grant(role);
  }

  /**
   * A new employee without an email, who works on the restaurant's tills with a PIN (KAN-495).
   *
   * @param unusablePasswordHash an encoded random password nobody knows
   * @param name the name people read
   * @return the employee, as staff
   */
  public static User withoutEmail(String unusablePasswordHash, String name) {
    return new User(unusablePasswordHash, name, Role.STAFF);
  }

  /**
   * The form emails are stored and looked up in, so {@code Ana@Example.com} and {@code
   * ana@example.com} are one account.
   *
   * @param email an email as typed
   * @return the email without surrounding spaces, in lower case
   */
  public static String normalizeEmail(String email) {
    return Objects.requireNonNull(email, "email").strip().toLowerCase(Locale.ROOT);
  }

  /**
   * The sign-in email of someone who signs in with one or gets mail. An employee added with only a
   * PIN does neither, so code that may meet one asks {@link #findEmail()}.
   *
   * @return the normalized email
   * @throws IllegalStateException when the person has none
   */
  public String getEmail() {
    return findEmail().orElseThrow(() -> new IllegalStateException("This person has no email"));
  }

  /**
   * The sign-in email, if the person has one.
   *
   * @return the normalized email, or empty for an employee added with only a PIN
   */
  public Optional<String> findEmail() {
    return Optional.ofNullable(email);
  }

  /**
   * The encoded password.
   *
   * @return the hash with its scheme prefix
   */
  public String getPasswordHash() {
    return passwordHash;
  }

  /**
   * The name people read.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * The phone number the person added to their account.
   *
   * @return the number in E.164 form, or empty when they gave none
   */
  public Optional<String> getPhone() {
    return Optional.ofNullable(phone);
  }

  /**
   * The number that the restaurant's payroll knows the person by (KAN-512).
   *
   * @return the number, or empty when they have none
   */
  public Optional<String> getEmployeeNumber() {
    return Optional.ofNullable(employeeNumber);
  }

  /**
   * Whether the user may sign in.
   *
   * @return the current status
   */
  public UserStatus getStatus() {
    return status;
  }

  /**
   * When the user proved they own the email.
   *
   * @return the time, or empty while the email is unverified
   */
  public Optional<Instant> getEmailVerifiedAt() {
    return Optional.ofNullable(emailVerifiedAt);
  }

  /**
   * Wrong passwords entered since the last successful sign-in.
   *
   * @return the count, as it was when the user was loaded
   */
  public int getFailedLoginCount() {
    return failedLoginCount;
  }

  /**
   * Whether sign-in is refused at the given time because of too many wrong passwords.
   *
   * @param now the time of the sign-in attempt
   * @return true while a lock set by failed sign-ins has not run out
   */
  public boolean isLockedAt(Instant now) {
    return lockedUntil != null && lockedUntil.isAfter(now);
  }

  /**
   * The roles the user holds.
   *
   * @return a copy of the roles
   */
  public Set<Role> getRoles() {
    Set<Role> held = EnumSet.noneOf(Role.class);
    roles.forEach(assignment -> held.add(assignment.getRole()));
    return held;
  }

  /**
   * The optimistic lock version, raised by every update.
   *
   * @return the version the row had when it was loaded or last saved
   */
  public long getVersion() {
    return version;
  }

  /**
   * The token version access tokens name; it rises whenever access changes (KAN-249).
   *
   * @return the current token version
   */
  public long getTokenVersion() {
    return tokenVersion;
  }

  /**
   * Changes the name people read.
   *
   * @param newName the new name, with at least one character that is not a space
   * @throws IllegalArgumentException when the name is blank
   */
  public void rename(String newName) {
    if (Objects.requireNonNull(newName, "newName").isBlank()) {
      throw new IllegalArgumentException("A name needs at least one character that is not a space");
    }
    name = newName;
  }

  /**
   * Sets or removes the account's phone number.
   *
   * @param newPhone the number in E.164 form, already checked, or {@code null} to remove it
   */
  public void changePhone(String newPhone) {
    if (!Objects.equals(phone, newPhone)) {
      phone = newPhone;
      UUID id = getId();
      if (id != null) {
        domainEvents.add(AuditEvent.onUser("PHONE_CHANGED", id));
      }
    }
  }

  /**
   * Sets or removes the number that payroll knows the person by (KAN-512).
   *
   * @param newNumber the number, or {@code null} to remove it
   */
  public void changeEmployeeNumber(String newNumber) {
    if (!Objects.equals(employeeNumber, newNumber)) {
      employeeNumber = newNumber;
      domainEvents.add(AuditEvent.onUser("EMPLOYEE_NUMBER_CHANGED", getId()));
    }
  }

  /**
   * Whether the person may see and set what people earn (KAN-513).
   *
   * @return true for an owner, and for a manager whom an owner allows it
   */
  public boolean seesPay() {
    return getStaffRole()
        .filter(role -> role == Role.OWNER || (role == Role.MANAGER && seesPay))
        .isPresent();
  }

  /**
   * Allows a manager to see and set what people earn, or ends it. It also ends with the role.
   *
   * @param allowed whether they may
   */
  public void allowPay(boolean allowed) {
    if (seesPay != allowed) {
      seesPay = allowed;
      domainEvents.add(
          AuditEvent.onUser(allowed ? "PAY_ACCESS_GIVEN" : "PAY_ACCESS_ENDED", getId()));
    }
  }

  /**
   * Deletes a customer's account for good (KAN-69). The row stays, because orders and payments name
   * it, but nothing in it says who it was: nobody can sign in with it or turn it on again, and the
   * email is free for a new account.
   *
   * @param erased the replacement for the name and email
   * @param unusablePasswordHash an encoded random password nobody knows
   * @param when the time of the deletion
   * @throws IllegalStateException when the account has a staff role
   */
  public void erase(CustomerIdentity erased, String unusablePasswordHash, Instant when) {
    if (getStaffRole().isPresent()) {
      throw new IllegalStateException("A staff account can't be deleted by its holder");
    }
    email = erased.erasedEmail();
    name = CustomerIdentity.ERASED_NAME;
    phone = null;
    emailVerifiedAt = null;
    passwordHash = Objects.requireNonNull(unusablePasswordHash, "unusablePasswordHash");
    status = UserStatus.DISABLED;
    deletedAt = Objects.requireNonNull(when, "when");
    accessChanged();
    domainEvents.add(AuditEvent.onUser("ACCOUNT_DELETED", erased.userId()));
  }

  /**
   * Whether the customer deleted the account.
   *
   * @return true once deleted; it never comes back
   */
  public boolean isDeleted() {
    return deletedAt != null;
  }

  /**
   * Gives the user a role. Granting a role they already hold changes nothing.
   *
   * @param role the role to add
   */
  public void grant(Role role) {
    Objects.requireNonNull(role, "role");
    if (!getRoles().contains(role)) {
      roles.add(new UserRole(this, role));
      accessChanged();
      audit("ROLE_GRANTED", role);
    }
  }

  /**
   * Takes a role away. Revoking a role they do not hold changes nothing.
   *
   * @param role the role to remove
   */
  public void revoke(Role role) {
    if (roles.removeIf(assignment -> assignment.getRole() == role)) {
      if (role == Role.MANAGER) {
        allowPay(false);
      }
      accessChanged();
      audit("ROLE_REVOKED", role);
    }
  }

  /**
   * Sets a new password chosen by the user or set by a reset. Ends every session signed in with the
   * old one, and records {@link PasswordChanged} so the user is told.
   *
   * @param newPasswordHash the encoded new password, with its scheme prefix
   */
  public void changePassword(String newPasswordHash) {
    passwordHash = Objects.requireNonNull(newPasswordHash, "newPasswordHash");
    invitedAt = null;
    accessChanged();
    UUID id = getId();
    if (id != null) {
      domainEvents.add(new PasswordChanged(id));
      domainEvents.add(AuditEvent.onUser("PASSWORD_CHANGED", id));
    }
  }

  /**
   * Records that the person was invited and has not chosen a password yet.
   *
   * @param when the time of the invitation
   */
  public void markInvited(Instant when) {
    invitedAt = Objects.requireNonNull(when, "when");
  }

  /**
   * Invites an employee who had only a PIN to an address, where they choose a password (KAN-495).
   * Their PIN goes on working.
   *
   * @param address the email address, in any case; it is stored normalized
   * @param when the time of the invitation
   * @throws IllegalStateException when the person already has an email
   */
  public void inviteAt(String address, Instant when) {
    if (email != null) {
      throw new IllegalStateException("This person already has an email");
    }
    email = normalizeEmail(address);
    markInvited(when);
  }

  /**
   * Takes back a pending invitation and keeps the person, who works on the tills with a PIN as
   * staff (KAN-495).
   *
   * @throws IllegalStateException when no invitation is pending
   */
  public void withdrawInvitation() {
    if (invitedAt == null) {
      throw new IllegalStateException("No invitation is pending");
    }
    changeStaffRole(Role.STAFF);
    invitedAt = null;
    email = null;
  }

  /**
   * Takes over an account whose owner never confirmed the email, for a staff invitation to that
   * address (KAN-241). Whoever signed up with it may not own the inbox, so their password stops
   * working, their sessions end, the name becomes the invited one and the account waits for the
   * invited person to choose a password through the invitation link. A customer role is kept, so
   * the person can still order with the same account.
   *
   * @param unusablePasswordHash an encoded random password nobody knows
   * @param invitedName the name the inviter gave
   * @param role the staff role of the invitation
   * @param when the time of the invitation
   * @throws IllegalStateException when the email is verified or the account already has staff
   *     access, which an invitation must not take over
   */
  public void claimForInvitation(
      String unusablePasswordHash, String invitedName, Role role, Instant when) {
    if (emailVerifiedAt != null || getStaffRole().isPresent()) {
      throw new IllegalStateException("Only an unverified customer account can be claimed");
    }
    passwordHash = Objects.requireNonNull(unusablePasswordHash, "unusablePasswordHash");
    rename(invitedName);
    markInvited(when);
    changeStaffRole(role);
    accessChanged();
    UUID id = getId();
    if (id != null) {
      domainEvents.add(AuditEvent.onUser("UNVERIFIED_ACCOUNT_CLAIMED", id));
    }
  }

  /**
   * Whether the account may be given a staff role: its owner confirmed the email, or the account is
   * a pending invitation whose link went to that inbox (KAN-241).
   *
   * @return true when the email is verified or an invitation is pending
   */
  public boolean mayHoldStaffRole() {
    return emailVerifiedAt != null || invitedAt != null;
  }

  /**
   * When the person was invited, while they have not yet chosen a password.
   *
   * @return the time, or empty when no invitation is pending
   */
  public Optional<Instant> getInvitedAt() {
    return Optional.ofNullable(invitedAt);
  }

  /**
   * Replaces the encoded form of the same password, after a sign-in found it hashed at a weaker
   * setting. Sessions stay signed in, because the password itself did not change.
   *
   * @param newPasswordHash the same password encoded at the current setting
   */
  public void rehashPassword(String newPasswordHash) {
    passwordHash = Objects.requireNonNull(newPasswordHash, "newPasswordHash");
  }

  /**
   * Records that the user proved they own the email.
   *
   * @param verifiedAt when the proof arrived
   */
  public void markEmailVerified(Instant verifiedAt) {
    emailVerifiedAt = Objects.requireNonNull(verifiedAt, "verifiedAt");
  }

  /**
   * Switches the sign-in email to a new address the user just proved they own. Ends every session,
   * because they were signed in under the old address, and records {@link EmailChanged} so the old
   * address is told.
   *
   * @param newEmail the confirmed address, in any case; it is stored normalized
   * @param verifiedAt when the user confirmed it
   */
  public void changeEmail(String newEmail, Instant verifiedAt) {
    email = normalizeEmail(newEmail);
    markEmailVerified(verifiedAt);
    accessChanged();
    UUID id = getId();
    if (id != null) {
      domainEvents.add(new EmailChanged(id));
      domainEvents.add(AuditEvent.onUser("EMAIL_CHANGED", id));
    }
  }

  /** Stops the user from signing in while keeping the account and its history. */
  public void disable() {
    if (status != UserStatus.DISABLED) {
      status = UserStatus.DISABLED;
      accessChanged();
      UUID id = getId();
      if (id != null) {
        domainEvents.add(AuditEvent.onUser("USER_DISABLED", id));
      }
    }
  }

  /** Lets a disabled user sign in again. Their old sessions stay ended. */
  public void enable() {
    if (status != UserStatus.ACTIVE) {
      status = UserStatus.ACTIVE;
      tokenVersion++;
      UUID id = getId();
      if (id != null) {
        domainEvents.add(AuditEvent.onUser("USER_ENABLED", id));
      }
    }
  }

  /**
   * The highest staff role the user holds.
   *
   * @return owner, manager or staff, or empty for a customer only
   */
  public Optional<Role> getStaffRole() {
    return getRoles().stream().filter(Role::isStaff).max(Comparator.naturalOrder());
  }

  /**
   * Whether the user is only a guest of the restaurant, so that emails about their account come
   * from the restaurant and not from the platform.
   *
   * @return true without a staff role
   */
  public boolean isGuest() {
    return getStaffRole().isEmpty();
  }

  /**
   * Makes the user's staff role the given one, removing any other staff role. A customer role is
   * kept. Each grant and removal is audited and ends the user's sessions.
   *
   * @param role owner, manager or staff
   * @throws IllegalArgumentException when the role is not a staff role
   */
  public void changeStaffRole(Role role) {
    if (!Objects.requireNonNull(role, "role").isStaff()) {
      throw new IllegalArgumentException("Not a staff role: %s".formatted(role));
    }
    grant(role);
    for (Role held : List.copyOf(getRoles())) {
      if (held.isStaff() && held != role) {
        revoke(held);
      }
    }
  }

  /**
   * The events waiting to be published when this user is saved.
   *
   * @return the pending events, oldest first
   */
  @DomainEvents
  Collection<Object> domainEvents() {
    return List.copyOf(domainEvents);
  }

  /** Forgets the events Spring Data has just published. */
  @AfterDomainEventPublication
  void clearDomainEvents() {
    domainEvents.clear();
  }

  // Records a role change in the audit log. The target names the user and the role, so the entry
  // says which role without a separate column. A user not yet saved records nothing.
  private void audit(String action, Role role) {
    UUID id = getId();
    if (id != null) {
      domainEvents.add(
          new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, "user_role", id + ":" + role)
              .withDetail("Role: %s".formatted(role)));
    }
  }

  // A user not yet saved has no sessions to end, so a change made before the first save records
  // nothing. One pending event is enough however many changes are made before the save.
  private void accessChanged() {
    tokenVersion++;
    UUID id = getId();
    if (id != null && !domainEvents.contains(new UserAccessChanged(id))) {
      domainEvents.add(new UserAccessChanged(id));
    }
  }

  /** Refuses every access token issued before now, for signing out everywhere (KAN-249). */
  public void revokeAccessTokens() {
    tokenVersion++;
  }
}

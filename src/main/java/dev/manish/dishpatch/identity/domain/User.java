package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.OptimisticLock;

/**
 * A person who signs in to one tenant: a customer or a member of staff. The same email in another
 * tenant is another user.
 *
 * <p>The tenant is a plain column until automatic tenant filtering (KAN-51) marks it as the tenant
 * id. Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "users")
public class User extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private UUID tenantId;

  @Column(nullable = false)
  private String email;

  @Column(nullable = false)
  private String passwordHash;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private UserStatus status;

  private Instant emailVerifiedAt;

  @OneToMany(mappedBy = "user", cascade = CascadeType.ALL, orphanRemoval = true)
  // Roles live in their own table, so without this a role change alone would not raise version.
  @OptimisticLock(excluded = false)
  private Set<UserRole> roles = new HashSet<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected User() {}

  /**
   * A new, active user with an unverified email.
   *
   * @param tenantId the tenant the user signs in to
   * @param email the email address, in any case; it is stored normalized
   * @param passwordHash the encoded password, with its scheme prefix
   * @param name the name people read
   * @param role the user's first role
   */
  // The first role row keeps a reference to this user for Hibernate and reads nothing from it
  // before the constructor finishes.
  @SuppressWarnings("this-escape")
  public User(UUID tenantId, String email, String passwordHash, String name, Role role) {
    this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
    this.email = normalizeEmail(email);
    this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
    this.name = Objects.requireNonNull(name, "name");
    this.status = UserStatus.ACTIVE;
    grant(role);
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
   * The tenant the user signs in to.
   *
   * @return the tenant id
   */
  public UUID getTenantId() {
    return tenantId;
  }

  /**
   * The sign-in email.
   *
   * @return the normalized email
   */
  public String getEmail() {
    return email;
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
   * Gives the user a role. Granting a role they already hold changes nothing.
   *
   * @param role the role to add
   */
  public void grant(Role role) {
    Objects.requireNonNull(role, "role");
    if (!getRoles().contains(role)) {
      roles.add(new UserRole(this, role));
    }
  }

  /**
   * Takes a role away. Revoking a role they do not hold changes nothing.
   *
   * @param role the role to remove
   */
  public void revoke(Role role) {
    roles.removeIf(assignment -> assignment.getRole() == role);
  }

  /**
   * Replaces the encoded password, after a password change or a rehash at a stronger setting.
   *
   * @param newPasswordHash the encoded password, with its scheme prefix
   */
  public void changePasswordHash(String newPasswordHash) {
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

  /** Stops the user from signing in while keeping the account and its history. */
  public void disable() {
    status = UserStatus.DISABLED;
  }
}

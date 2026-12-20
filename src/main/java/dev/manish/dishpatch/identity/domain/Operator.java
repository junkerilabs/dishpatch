package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A platform operator (KAN-154): someone who runs the platform. Operators are kept apart from every
 * tenant's users, in their own table, so no tenant query can reach them.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "platform_operators")
@GlobalEntity("operators belong to the platform, not to a tenant")
public class Operator extends AuditedEntity {

  @Column(nullable = false)
  private String email;

  @Column(nullable = false)
  private String passwordHash;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private OperatorRole role;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private UserStatus status;

  // Kept by sign-in in single statements, like tenant users' lockout, so the entity only reads
  // them.
  @Column(insertable = false, updatable = false)
  private int failedLoginCount;

  @Column(insertable = false, updatable = false)
  private Instant lockedUntil;

  private Instant lastSignInAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Operator() {}

  /**
   * A new active operator.
   *
   * @param email the email address, in any case; it is stored normalized
   * @param passwordHash the encoded password, with its scheme prefix
   * @param name the name people read
   */
  public Operator(String email, String passwordHash, String name) {
    this.email = User.normalizeEmail(Objects.requireNonNull(email, "email"));
    this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
    this.name = Objects.requireNonNull(name, "name").strip();
    this.role = OperatorRole.OPERATOR;
    this.status = UserStatus.ACTIVE;
  }

  /**
   * The email the operator signs in with.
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
   * What the operator may do.
   *
   * @return the role
   */
  public OperatorRole getRole() {
    return role;
  }

  /**
   * Whether the operator may sign in.
   *
   * @return the status
   */
  public UserStatus getStatus() {
    return status;
  }

  /**
   * Wrong passwords in a row, as they were when the operator was loaded.
   *
   * @return the count
   */
  public int getFailedLoginCount() {
    return failedLoginCount;
  }

  /**
   * Until when sign-in is refused after too many wrong passwords.
   *
   * @return the time, or empty when not locked
   */
  public Optional<Instant> getLockedUntil() {
    return Optional.ofNullable(lockedUntil);
  }

  /**
   * The last successful sign-in.
   *
   * @return the time, or empty before the first
   */
  public Optional<Instant> getLastSignInAt() {
    return Optional.ofNullable(lastSignInAt);
  }

  /**
   * The version, for optimistic locking.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Replaces the password.
   *
   * @param newHash the encoded new password
   */
  public void changePassword(String newHash) {
    passwordHash = Objects.requireNonNull(newHash, "newHash");
  }

  /**
   * Records a successful sign-in.
   *
   * @param when the time of the sign-in
   */
  public void signedIn(Instant when) {
    lastSignInAt = Objects.requireNonNull(when, "when");
  }

  /** Stops the operator from signing in. */
  public void disable() {
    status = UserStatus.DISABLED;
  }

  /** Lets a disabled operator sign in again. */
  public void enable() {
    status = UserStatus.ACTIVE;
  }
}

package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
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

  /** Caps the doubling well before a long overflows; the longest lock applies long before. */
  private static final int MAX_DOUBLINGS = 30;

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

  // Changed only by sign-in, which loads the row with a write lock first.
  @Column(nullable = false)
  private int failedLoginCount;

  private Instant lockedUntil;

  private Instant lastSignInAt;

  /** Set from the invitation until the operator chooses a password (KAN-321). */
  private Instant invitedAt;

  private String invitationTokenHash;

  private Instant invitationExpiresAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  // Rises on every password or status change, so earlier access tokens are refused at once
  // (KAN-249).
  @Column(nullable = false)
  private long tokenVersion;

  /** For Hibernate, which creates instances when it loads rows. */
  protected Operator() {}

  /**
   * A new active operator.
   *
   * @param email the email address, in any case; it is stored normalized
   * @param passwordHash the encoded password, with its scheme prefix
   * @param name the name people read
   * @param role what the operator may do
   */
  public Operator(String email, String passwordHash, String name, OperatorRole role) {
    this.email = User.normalizeEmail(Objects.requireNonNull(email, "email"));
    this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
    this.name = Objects.requireNonNull(name, "name").strip();
    this.role = Objects.requireNonNull(role, "role");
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
   * Counts one more wrong password, and locks sign-in once the count reaches the threshold: the
   * first lock, doubling with each further wrong password, up to the longest. Below the threshold
   * any earlier lock stays as it was.
   *
   * @param now the time of the attempt
   * @param threshold the count at which the first lock starts
   * @param firstLock how long the first lock lasts
   * @param maxLock the longest lock
   * @return the count of wrong passwords after this one
   */
  public int recordWrongPassword(Instant now, int threshold, Duration firstLock, Duration maxLock) {
    failedLoginCount++;
    if (failedLoginCount >= threshold) {
      int doublings = Math.min(failedLoginCount - threshold, MAX_DOUBLINGS);
      Duration lock = firstLock.multipliedBy(1L << doublings);
      lockedUntil = now.plus(lock.compareTo(maxLock) > 0 ? maxLock : lock);
    }
    return failedLoginCount;
  }

  /**
   * Clears the wrong-password count and any lock after a successful sign-in.
   *
   * @return {@code true} when there was something to clear
   */
  public boolean clearWrongPasswords() {
    boolean changed = failedLoginCount > 0 || lockedUntil != null;
    failedLoginCount = 0;
    lockedUntil = null;
    return changed;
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
   * The token version access tokens name; it rises whenever access changes (KAN-249).
   *
   * @return the current token version
   */
  public long getTokenVersion() {
    return tokenVersion;
  }

  /**
   * Records that the operator was invited and has not chosen a password yet (KAN-321).
   *
   * @param when the time of the invitation
   */
  public void markInvited(Instant when) {
    invitedAt = Objects.requireNonNull(when, "when");
  }

  /**
   * When the operator was invited, while they have not chosen a password yet.
   *
   * @return the time, or empty once they have a password
   */
  public Optional<Instant> getInvitedAt() {
    return Optional.ofNullable(invitedAt);
  }

  /**
   * Puts a new invitation link in place of the one before.
   *
   * @param tokenHash the SHA-256 hash of the link's token, in hex
   * @param expiresAt when the link stops working
   */
  public void issueInvitation(String tokenHash, Instant expiresAt) {
    invitationTokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
    invitationExpiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Ends the invitation link at once, while the operator stays invited and waits for a new one. */
  public void withdrawInvitationLink() {
    invitationTokenHash = null;
    invitationExpiresAt = null;
  }

  /**
   * Whether the newest invitation link still works.
   *
   * @param now the time of the check
   * @return true while there is a link and it has not expired
   */
  public boolean isInvitationUsable(Instant now) {
    return invitationTokenHash != null && now.isBefore(invitationExpiresAt);
  }

  /**
   * Replaces the password. An invitation that was still open ends with it.
   *
   * @param newHash the encoded new password
   */
  public void changePassword(String newHash) {
    passwordHash = Objects.requireNonNull(newHash, "newHash");
    invitedAt = null;
    invitationTokenHash = null;
    invitationExpiresAt = null;
    tokenVersion++;
  }

  /**
   * Replaces the encoded form of the same password, after a sign-in found it hashed at a weaker
   * setting. The password itself did not change, so sessions and tokens stay valid.
   *
   * @param newHash the same password encoded at the current setting
   */
  public void rehashPassword(String newHash) {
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

  /** Stops the operator from signing in, and refuses access tokens issued before now. */
  public void disable() {
    if (status != UserStatus.DISABLED) {
      status = UserStatus.DISABLED;
      tokenVersion++;
    }
  }

  /** Lets a disabled operator sign in again; tokens from before the disable stay refused. */
  public void enable() {
    if (status != UserStatus.ACTIVE) {
      status = UserStatus.ACTIVE;
      tokenVersion++;
    }
  }

  /**
   * Refuses every access token issued before now, for ending all of an operator's sessions or
   * resetting their authenticator (KAN-249).
   */
  public void revokeAccessTokens() {
    tokenVersion++;
  }
}

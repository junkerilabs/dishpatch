package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A request to change a user's email that waits for the new address to be confirmed (KAN-63). The
 * new address receives a single-use link; only the SHA-256 hash of its token is stored.
 */
@Entity
@Table(name = "email_changes")
public class EmailChange extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String oldEmail;

  @Column(nullable = false, updatable = false)
  private String newEmail;

  private String tokenHash;

  @Column(nullable = false)
  private Instant expiresAt;

  private Instant usedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected EmailChange() {}

  /**
   * A new request in the current tenant, with no token until its email is sent.
   *
   * @param userId the user whose email changes
   * @param oldEmail the address the user has now
   * @param newEmail the address to change to, in any case; it is stored normalized
   * @param expiresAt when the request stops being accepted
   */
  public EmailChange(UUID userId, String oldEmail, String newEmail, Instant expiresAt) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.oldEmail = Objects.requireNonNull(oldEmail, "oldEmail");
    this.newEmail = User.normalizeEmail(newEmail);
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /**
   * The user whose email changes.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The address the user had when they asked.
   *
   * @return the old address
   */
  public String getOldEmail() {
    return oldEmail;
  }

  /**
   * The address to change to.
   *
   * @return the normalized new address
   */
  public String getNewEmail() {
    return newEmail;
  }

  /**
   * The stored hash of the token the email carries.
   *
   * @return 64 lower-case hex digits, or empty until the email is sent
   */
  public Optional<String> getTokenHash() {
    return Optional.ofNullable(tokenHash);
  }

  /**
   * When the request stops being accepted.
   *
   * @return the expiry time
   */
  public Instant getExpiresAt() {
    return expiresAt;
  }

  /**
   * When the new address was confirmed.
   *
   * @return the time, or empty while the request waits
   */
  public Optional<Instant> getUsedAt() {
    return Optional.ofNullable(usedAt);
  }

  /**
   * Whether the request can still be confirmed.
   *
   * @param now the current time
   * @return true when it is unconfirmed and not expired
   */
  public boolean isPendingAt(Instant now) {
    return usedAt == null && expiresAt.isAfter(now);
  }

  /**
   * Sets the token that the email carries, replacing any earlier one, so only the newest link
   * works.
   *
   * @param newTokenHash the SHA-256 hash of the token value, as 64 lower-case hex digits
   */
  public void issueToken(String newTokenHash) {
    tokenHash = Objects.requireNonNull(newTokenHash, "newTokenHash");
  }

  /**
   * Records that the new address was confirmed, so the link cannot be used again.
   *
   * @param when the time of the confirmation
   */
  public void markUsed(Instant when) {
    usedAt = Objects.requireNonNull(when, "when");
  }
}

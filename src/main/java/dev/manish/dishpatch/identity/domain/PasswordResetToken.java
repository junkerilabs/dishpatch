package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A single-use password reset token (KAN-62). The user receives the random value by email; only its
 * SHA-256 hash is stored.
 */
@Entity
@Table(name = "password_reset_tokens")
public class PasswordResetToken extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private UUID tenantId;

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  private Instant usedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PasswordResetToken() {}

  /**
   * A new, unused token.
   *
   * @param tenantId the user's tenant
   * @param userId the user whose password the token resets
   * @param tokenHash the SHA-256 hash of the token value, as 64 lower-case hex digits
   * @param expiresAt when the token stops being accepted
   */
  public PasswordResetToken(UUID tenantId, UUID userId, String tokenHash, Instant expiresAt) {
    this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
    this.userId = Objects.requireNonNull(userId, "userId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /**
   * The user's tenant.
   *
   * @return the tenant id
   */
  public UUID getTenantId() {
    return tenantId;
  }

  /**
   * The user whose password the token resets.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The stored hash of the token value.
   *
   * @return 64 lower-case hex digits
   */
  public String getTokenHash() {
    return tokenHash;
  }

  /**
   * When the token stops being accepted.
   *
   * @return the expiry time
   */
  public Instant getExpiresAt() {
    return expiresAt;
  }

  /**
   * When the token reset the password.
   *
   * @return the time, or empty while the token is unused
   */
  public Optional<Instant> getUsedAt() {
    return Optional.ofNullable(usedAt);
  }

  /**
   * Spends the token, so it cannot reset the password again.
   *
   * @param when the time of the reset
   */
  public void markUsed(Instant when) {
    usedAt = Objects.requireNonNull(when, "when");
  }
}

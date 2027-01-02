package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A single-use token from an emailed link (KAN-62), for one {@link PasswordResetTokenPurpose}. The
 * user receives the random value by email; only its SHA-256 hash is stored.
 */
@Entity
@Table(name = "password_reset_tokens")
public class PasswordResetToken extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PasswordResetTokenPurpose purpose;

  private Instant usedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PasswordResetToken() {}

  /**
   * A new, unused token in the current tenant.
   *
   * @param userId the user whose password the token resets
   * @param tokenHash the SHA-256 hash of the token value, as 64 lower-case hex digits
   * @param expiresAt when the token stops being accepted
   * @param purpose what the token is for; only same-purpose tokens are spent together (KAN-251)
   */
  public PasswordResetToken(
      UUID userId, String tokenHash, Instant expiresAt, PasswordResetTokenPurpose purpose) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    this.purpose = Objects.requireNonNull(purpose, "purpose");
  }

  /**
   * A reset token.
   *
   * @param userId the user whose password the token resets
   * @param tokenHash the SHA-256 hash of the token value, as 64 lower-case hex digits
   * @param expiresAt when the token stops being accepted
   */
  public PasswordResetToken(UUID userId, String tokenHash, Instant expiresAt) {
    this(userId, tokenHash, expiresAt, PasswordResetTokenPurpose.RESET);
  }

  /**
   * What the token is for.
   *
   * @return the purpose
   */
  public PasswordResetTokenPurpose getPurpose() {
    return purpose;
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

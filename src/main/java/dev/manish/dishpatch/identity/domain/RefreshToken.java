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
 * One refresh token in a sign-in session. The client holds the random value; only its SHA-256 hash
 * is stored. Tokens issued by rotating each other share a family, so a retired token presented
 * again can revoke the whole session (KAN-60).
 */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken extends TenantOwnedEntity implements RotatingToken {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private UUID familyId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  /** Null on tokens written before KAN-250 or by the previous version; see the getter. */
  @Column(updatable = false)
  private Instant familyExpiresAt;

  private Instant usedAt;

  private Instant revokedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected RefreshToken() {}

  /**
   * A new, unused token in the current tenant.
   *
   * @param userId the user the token signs in
   * @param familyId the session the token belongs to
   * @param tokenHash the SHA-256 hash of the token value, as 64 lower-case hex digits
   * @param expiresAt when the token stops being accepted
   */
  public RefreshToken(
      UUID userId, UUID familyId, String tokenHash, Instant expiresAt, Instant familyExpiresAt) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.familyId = Objects.requireNonNull(familyId, "familyId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    this.familyExpiresAt = Objects.requireNonNull(familyExpiresAt, "familyExpiresAt");
  }

  /**
   * The user the token signs in.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  @Override
  public UUID getSubjectId() {
    return userId;
  }

  /**
   * The session the token belongs to.
   *
   * @return the family id shared by every token rotated from the first
   */
  @Override
  public UUID getFamilyId() {
    return familyId;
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
  @Override
  public Instant getExpiresAt() {
    return expiresAt;
  }

  @Override
  public Instant getFamilyExpiresAt() {
    // A token written without a family expiry, by the previous version during a rolling deploy
    // or after a rollback, caps its family at its own expiry.
    return familyExpiresAt != null ? familyExpiresAt : expiresAt;
  }

  /**
   * When the token was exchanged for the next one.
   *
   * @return the time, or empty while the token is unused
   */
  @Override
  public Optional<Instant> getUsedAt() {
    return Optional.ofNullable(usedAt);
  }

  /**
   * When the token's session was ended.
   *
   * @return the time, or empty while the session is live
   */
  @Override
  public Optional<Instant> getRevokedAt() {
    return Optional.ofNullable(revokedAt);
  }

  /**
   * Retires the token after it was exchanged for the next one in its family.
   *
   * @param when the time of the exchange
   */
  @Override
  public void markUsed(Instant when) {
    usedAt = Objects.requireNonNull(when, "when");
  }

  /**
   * Ends the token's session, on logout or when a retired token is reused.
   *
   * @param when the time of revocation
   */
  public void revoke(Instant when) {
    revokedAt = Objects.requireNonNull(when, "when");
  }
}

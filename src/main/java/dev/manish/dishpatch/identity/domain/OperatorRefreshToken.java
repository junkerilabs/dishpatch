package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An operator's refresh token, stored as its SHA-256 hash. Tokens rotate within a family, so a
 * reused one shows the family was stolen, exactly as for tenant users' tokens.
 */
@Entity
@Table(name = "operator_refresh_tokens")
@GlobalEntity("operator sessions belong to the platform, not to a tenant")
public class OperatorRefreshToken extends AuditedEntity implements RotatingToken {

  @Column(nullable = false, updatable = false)
  private UUID operatorId;

  @Column(nullable = false, updatable = false)
  private UUID familyId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  @Column(nullable = false, updatable = false)
  private Instant familyExpiresAt;

  private Instant usedAt;

  private Instant revokedAt;

  @Column(nullable = false, updatable = false)
  private boolean secondStepPassed;

  @Column(updatable = false)
  private Instant sessionStartedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OperatorRefreshToken() {}

  /**
   * A new token.
   *
   * @param operatorId the operator it signs in
   * @param familyId the rotation family
   * @param tokenHash the SHA-256 hash of the token, in hex
   * @param expiresAt when it stops working
   * @param familyExpiresAt when the whole session stops, however actively it refreshes (KAN-250)
   * @param secondStepPassed whether its session passed the authenticator app step (KAN-244)
   * @param sessionStartedAt when its session started, when the authenticator code was entered
   *     (KAN-242)
   */
  public OperatorRefreshToken(
      UUID operatorId,
      UUID familyId,
      String tokenHash,
      Instant expiresAt,
      Instant familyExpiresAt,
      boolean secondStepPassed,
      Instant sessionStartedAt) {
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
    this.familyId = Objects.requireNonNull(familyId, "familyId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    this.familyExpiresAt = Objects.requireNonNull(familyExpiresAt, "familyExpiresAt");
    this.secondStepPassed = secondStepPassed;
    this.sessionStartedAt = Objects.requireNonNull(sessionStartedAt, "sessionStartedAt");
  }

  /**
   * A new token whose family ends when it does.
   *
   * @param operatorId who it signs in
   * @param familyId the session
   * @param tokenHash the SHA-256 hash of the token value
   * @param expiresAt when the token and its family stop being accepted
   * @param secondStepPassed whether its session passed the authenticator app step (KAN-244)
   * @param sessionStartedAt when its session started, when the authenticator code was entered
   */
  public OperatorRefreshToken(
      UUID operatorId,
      UUID familyId,
      String tokenHash,
      Instant expiresAt,
      boolean secondStepPassed,
      Instant sessionStartedAt) {
    this(operatorId, familyId, tokenHash, expiresAt, expiresAt, secondStepPassed, sessionStartedAt);
  }

  /**
   * Whether its session passed the authenticator app step.
   *
   * @return true for sessions started after both steps
   */
  public boolean isSecondStepPassed() {
    return secondStepPassed;
  }

  /**
   * The operator it signs in.
   *
   * @return the operator id
   */
  public UUID getOperatorId() {
    return operatorId;
  }

  @Override
  public UUID getSubjectId() {
    return getOperatorId();
  }

  /**
   * The rotation family.
   *
   * @return the family id
   */
  @Override
  public UUID getFamilyId() {
    return familyId;
  }

  /**
   * When it stops working.
   *
   * @return the expiry time
   */
  @Override
  public Instant getExpiresAt() {
    return expiresAt;
  }

  @Override
  public Instant getFamilyExpiresAt() {
    return familyExpiresAt;
  }

  /**
   * When it was exchanged for a new one.
   *
   * @return the time, or empty while unused
   */
  @Override
  public Optional<Instant> getUsedAt() {
    return Optional.ofNullable(usedAt);
  }

  /**
   * When it was revoked.
   *
   * @return the time, or empty while not revoked
   */
  @Override
  public Optional<Instant> getRevokedAt() {
    return Optional.ofNullable(revokedAt);
  }

  /**
   * Marks it exchanged.
   *
   * @param when the time of the exchange
   */
  @Override
  public void markUsed(Instant when) {
    usedAt = Objects.requireNonNull(when, "when");
  }

  /**
   * Revokes it.
   *
   * @param when the time of the revocation
   */
  public void revoke(Instant when) {
    revokedAt = Objects.requireNonNull(when, "when");
  }
}

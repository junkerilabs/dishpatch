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
 * An operator working inside one restaurant (KAN-349). Its access token names this row, which is
 * read on every request, so ending it stops the token at once. It is never made longer: to go on
 * after it ends, the operator starts another.
 */
@Entity
@Table(name = "operator_access_sessions")
@GlobalEntity("an operator's session, which signing out ends in every restaurant at once")
public class OperatorAccessSession extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private UUID operatorId;

  @Column(nullable = false, updatable = false)
  private UUID tenantId;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  private Instant endedAt;

  /** Read by queries only. */
  @SuppressWarnings("UnusedVariable")
  private String handoverCodeHash;

  private Instant handoverExpiresAt;

  private Instant handoverAuthenticatedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OperatorAccessSession() {}

  /**
   * A new session.
   *
   * @param operatorId the operator
   * @param tenantId the restaurant
   * @param expiresAt when it ends by itself
   */
  public OperatorAccessSession(UUID operatorId, UUID tenantId, Instant expiresAt) {
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
    this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /**
   * The operator.
   *
   * @return the operator id
   */
  public UUID getOperatorId() {
    return operatorId;
  }

  /**
   * The restaurant.
   *
   * @return the tenant id
   */
  public UUID getTenantId() {
    return tenantId;
  }

  /**
   * When the session ends by itself.
   *
   * @return the time
   */
  public Instant getExpiresAt() {
    return expiresAt;
  }

  /**
   * Lets one browser window take this session over with a code, in place of any earlier code.
   *
   * @param codeHash the code's hash
   * @param usableUntil when the code stops working
   * @param authenticatedAt when the operator last entered an authenticator code
   */
  public void offerHandover(String codeHash, Instant usableUntil, Instant authenticatedAt) {
    this.handoverCodeHash = Objects.requireNonNull(codeHash, "codeHash");
    this.handoverExpiresAt = Objects.requireNonNull(usableUntil, "usableUntil");
    this.handoverAuthenticatedAt = Objects.requireNonNull(authenticatedAt, "authenticatedAt");
  }

  /**
   * Uses the handover code up, whether or not it still works.
   *
   * @param now the time of the attempt
   * @return when the operator last entered an authenticator code, or empty when the handover code
   *     or the session is over
   */
  public Optional<Instant> useHandover(Instant now) {
    final Optional<Instant> authenticated =
        Optional.ofNullable(handoverAuthenticatedAt)
            .filter(at -> isOpen(now) && now.isBefore(handoverExpiresAt));
    handoverCodeHash = null;
    handoverExpiresAt = null;
    handoverAuthenticatedAt = null;
    return authenticated;
  }

  /**
   * Whether the operator may still work in the restaurant.
   *
   * @param now the time of the check
   * @return true while it was not ended and has not expired
   */
  public boolean isOpen(Instant now) {
    return endedAt == null && now.isBefore(expiresAt);
  }
}

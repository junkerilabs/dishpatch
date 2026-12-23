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
 * One operator sign-in attempt between the password and the second step (KAN-245). The
 * password-step token names this row in its {@code jti} claim; the row is spent exactly once, when
 * the second step succeeds or enrolment is restarted, so the token cannot be replayed or carried
 * into another sign-in.
 */
@Entity
@Table(name = "operator_password_steps")
@GlobalEntity("operator sign-in belongs to the platform, not to a tenant")
public class OperatorPasswordStep extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private UUID operatorId;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  private Instant usedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OperatorPasswordStep() {}

  /**
   * A new attempt.
   *
   * @param operatorId the operator whose password was right
   * @param expiresAt when the attempt stops being accepted
   */
  public OperatorPasswordStep(UUID operatorId, Instant expiresAt) {
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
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
   * When the attempt stops being accepted.
   *
   * @return the expiry time
   */
  public Instant getExpiresAt() {
    return expiresAt;
  }

  /**
   * When the attempt was spent.
   *
   * @return the time, or empty while it is still usable
   */
  public Optional<Instant> getUsedAt() {
    return Optional.ofNullable(usedAt);
  }
}

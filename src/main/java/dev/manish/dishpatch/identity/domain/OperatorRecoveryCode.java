package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One of an operator's one-time recovery codes (KAN-199), stored as a password hash. */
@Entity
@Table(name = "operator_recovery_codes")
@GlobalEntity("operator sign-in belongs to the platform, not to a tenant")
public class OperatorRecoveryCode extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private UUID operatorId;

  @Column(nullable = false, updatable = false)
  private String codeHash;

  /** Set only by a single update statement, so one code cannot be used twice in parallel. */
  @Column(insertable = false, updatable = false)
  private Instant usedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OperatorRecoveryCode() {}

  /**
   * A new, unused code.
   *
   * @param operatorId the operator
   * @param codeHash the code's hash
   */
  public OperatorRecoveryCode(UUID operatorId, String codeHash) {
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
    this.codeHash = Objects.requireNonNull(codeHash, "codeHash");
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
   * The code's hash.
   *
   * @return the hash
   */
  public String getCodeHash() {
    return codeHash;
  }

  /**
   * Whether the code was used.
   *
   * @return true once used
   */
  public boolean isUsed() {
    return usedAt != null;
  }
}

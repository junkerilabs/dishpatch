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
 * An operator's authenticator app (KAN-199): the shared secret, encrypted, and whether the operator
 * has proved it with a code yet.
 */
@Entity
@Table(name = "operator_totp_enrolments")
@GlobalEntity("operator sign-in belongs to the platform, not to a tenant")
public class OperatorTotpEnrolment extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private UUID operatorId;

  @Column(nullable = false)
  private String secretCiphertext;

  private Instant confirmedAt;

  /** Moved forward only by a single update statement, so two uses of one code cannot both pass. */
  @Column(insertable = false, updatable = false)
  private Long lastUsedStep;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OperatorTotpEnrolment() {}

  /**
   * An enrolment the operator has started but not yet confirmed.
   *
   * @param operatorId the operator
   * @param secretCiphertext the encrypted shared secret
   */
  public OperatorTotpEnrolment(UUID operatorId, String secretCiphertext) {
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
    this.secretCiphertext = Objects.requireNonNull(secretCiphertext, "secretCiphertext");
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
   * The shared secret, encrypted.
   *
   * @return the ciphertext
   */
  public String getSecretCiphertext() {
    return secretCiphertext;
  }

  /**
   * When the operator proved the authenticator with a code.
   *
   * @return the time, or empty while the enrolment is unconfirmed
   */
  public Optional<Instant> getConfirmedAt() {
    return Optional.ofNullable(confirmedAt);
  }

  /**
   * The newest 30-second step whose code was accepted.
   *
   * @return the step, or empty before the first code
   */
  public Optional<Long> getLastUsedStep() {
    return Optional.ofNullable(lastUsedStep);
  }

  /**
   * Whether the operator has proved the authenticator with a code.
   *
   * @return true once confirmed
   */
  public boolean isConfirmed() {
    return confirmedAt != null;
  }

  /**
   * Starts over with a new secret, for an operator who restarts an unconfirmed enrolment.
   *
   * @param ciphertext the new encrypted secret
   * @throws IllegalStateException once the enrolment is confirmed
   */
  public void replaceSecret(String ciphertext) {
    if (isConfirmed()) {
      throw new IllegalStateException("A confirmed authenticator is reset, not replaced");
    }
    this.secretCiphertext = Objects.requireNonNull(ciphertext, "ciphertext");
  }

  /**
   * Stores the secret encrypted with another key, after a key rotation.
   *
   * @param ciphertext the same secret, encrypted again
   */
  public void reencrypt(String ciphertext) {
    this.secretCiphertext = Objects.requireNonNull(ciphertext, "ciphertext");
  }

  /**
   * Records that the operator proved the authenticator.
   *
   * @param now the time
   */
  public void confirm(Instant now) {
    this.confirmedAt = Objects.requireNonNull(now, "now");
  }
}

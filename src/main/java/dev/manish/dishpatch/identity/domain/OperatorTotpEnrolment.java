package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Duration;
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

  /** When an unconfirmed secret stops being confirmable (KAN-246); empty once confirmed. */
  private Instant pendingExpiresAt;

  /** Enrolment starts in the current window, for the restart limit (KAN-246). */
  @Column(nullable = false)
  private int startCount;

  /** When the current restart-limit window began (KAN-246). */
  private Instant startsWindowStartedAt;

  /**
   * Moved forward only by a single update statement, so two uses of one code cannot both pass.
   * Replacing an unconfirmed secret clears it, also with a single update (KAN-246): the new
   * secret's first code may fall in the same step an earlier attempt used, and must not read as a
   * reused code.
   */
  @Column(insertable = false, updatable = false)
  private Long lastUsedStep;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OperatorTotpEnrolment() {}

  /**
   * An enrolment the operator has started but not yet confirmed.
   *
   * @param operatorId the operator
   * @param secretCiphertext the encrypted shared secret
   * @param pendingExpiresAt when this unconfirmed secret stops being confirmable
   * @param now the time enrolment started
   */
  public OperatorTotpEnrolment(
      UUID operatorId, String secretCiphertext, Instant pendingExpiresAt, Instant now) {
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
    this.secretCiphertext = Objects.requireNonNull(secretCiphertext, "secretCiphertext");
    this.pendingExpiresAt = Objects.requireNonNull(pendingExpiresAt, "pendingExpiresAt");
    this.startCount = 1;
    this.startsWindowStartedAt = Objects.requireNonNull(now, "now");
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
   * When the unconfirmed secret stops being confirmable.
   *
   * @return the time, or empty once confirmed or for a row from before expiry existed
   */
  public Optional<Instant> getPendingExpiresAt() {
    return Optional.ofNullable(pendingExpiresAt);
  }

  /**
   * Whether the unconfirmed secret has expired, so it can no longer be confirmed (KAN-246). A row
   * with no expiry (started before expiry existed) counts as expired once unconfirmed: enrolment is
   * restarted rather than confirming an unbounded secret.
   *
   * @param now the time of the check
   * @return true when unconfirmed and past its expiry
   */
  public boolean isPendingExpired(Instant now) {
    return !isConfirmed() && (pendingExpiresAt == null || !now.isBefore(pendingExpiresAt));
  }

  /**
   * Counts one more enrolment start in the window, opening a new window when the old one ran out.
   *
   * @param now the time of the start
   * @param window how long a window lasts
   * @param maxStarts the most starts one window allows
   * @return true when this start is within the limit and was counted
   */
  public boolean recordStart(Instant now, Duration window, int maxStarts) {
    if (startsWindowStartedAt == null || !now.isBefore(startsWindowStartedAt.plus(window))) {
      startsWindowStartedAt = now;
      startCount = 0;
    }
    if (startCount >= maxStarts) {
      return false;
    }
    startCount++;
    return true;
  }

  /**
   * Starts over with a new secret, for an operator who restarts an unconfirmed enrolment. The
   * caller clears the last used step with the repository's single update (KAN-246).
   *
   * @param ciphertext the new encrypted secret
   * @param pendingExpiresAt when the new secret stops being confirmable
   * @throws IllegalStateException once the enrolment is confirmed
   */
  public void replaceSecret(String ciphertext, Instant pendingExpiresAt) {
    if (isConfirmed()) {
      throw new IllegalStateException("A confirmed authenticator is reset, not replaced");
    }
    this.secretCiphertext = Objects.requireNonNull(ciphertext, "ciphertext");
    this.pendingExpiresAt = Objects.requireNonNull(pendingExpiresAt, "pendingExpiresAt");
  }

  /**
   * Records that the operator proved the authenticator.
   *
   * @param now the time
   */
  public void confirm(Instant now) {
    this.confirmedAt = Objects.requireNonNull(now, "now");
    this.pendingExpiresAt = null;
  }
}

package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A staff member's authenticator app (KAN-182): the shared secret, encrypted, and whether they
 * proved it with a code yet. Always read under a row lock before a code is checked, so two uses of
 * one code cannot both pass.
 */
@Entity
@Table(name = "user_authenticators")
public class UserAuthenticator extends TenantOwnedEntity {

  /** How long a new secret can be confirmed for. */
  static final Duration PENDING_TIME_TO_LIVE = Duration.ofMinutes(10);

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false)
  private String secretCiphertext;

  @Column(nullable = false)
  private Instant startedAt;

  private Instant confirmedAt;

  private Long lastUsedStep;

  /** For Hibernate, which creates instances when it loads rows. */
  protected UserAuthenticator() {}

  /**
   * An authenticator the person started to set up.
   *
   * @param userId the person
   * @param secretCiphertext the encrypted shared secret
   * @param now the time
   */
  public UserAuthenticator(UUID userId, String secretCiphertext, Instant now) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.secretCiphertext = Objects.requireNonNull(secretCiphertext, "secretCiphertext");
    this.startedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * The person.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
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
   * Whether the person proved the authenticator with a code.
   *
   * @return true once confirmed
   */
  public boolean isConfirmed() {
    return confirmedAt != null;
  }

  /**
   * Whether the secret still waits for its first code.
   *
   * @param now the time of the check
   * @return true while unconfirmed and started recently
   */
  public boolean isPending(Instant now) {
    return !isConfirmed() && now.isBefore(startedAt.plus(PENDING_TIME_TO_LIVE));
  }

  /**
   * Starts over with a new secret.
   *
   * @param ciphertext the new encrypted secret
   * @param now the time
   * @throws IllegalStateException once confirmed
   */
  public void restart(String ciphertext, Instant now) {
    if (isConfirmed()) {
      throw new IllegalStateException("A confirmed authenticator is removed, not replaced");
    }
    this.secretCiphertext = Objects.requireNonNull(ciphertext, "ciphertext");
    this.startedAt = Objects.requireNonNull(now, "now");
    this.lastUsedStep = null;
  }

  /**
   * Stores the same secret encrypted with another key.
   *
   * @param ciphertext the new ciphertext
   */
  public void moveTo(String ciphertext) {
    this.secretCiphertext = Objects.requireNonNull(ciphertext, "ciphertext");
  }

  /**
   * Accepts a right code once.
   *
   * @param step the code's 30-second step
   * @return false when that code, or a newer one, was used already
   */
  public boolean use(long step) {
    if (lastUsedStep != null && step <= lastUsedStep) {
      return false;
    }
    lastUsedStep = step;
    return true;
  }

  /**
   * Records that the person proved the authenticator.
   *
   * @param now the time
   */
  public void confirm(Instant now) {
    this.confirmedAt = Objects.requireNonNull(now, "now");
  }
}

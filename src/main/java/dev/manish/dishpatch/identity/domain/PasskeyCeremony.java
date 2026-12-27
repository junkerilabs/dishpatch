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
 * One attempt to add or use a passkey (KAN-190): the challenge sent to the browser, kept until the
 * browser answers. The application is stateless, so this row stands in for a web session.
 */
@Entity
@Table(name = "passkey_ceremonies")
public class PasskeyCeremony extends TenantOwnedEntity {

  @Column(updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private byte[] challenge;

  @Column(nullable = false, updatable = false)
  private String origin;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PasskeyCeremony() {}

  /**
   * A new attempt.
   *
   * @param userId the person adding a passkey, or {@code null} for a sign-in
   * @param challenge the random bytes the device signs
   * @param origin the website the attempt runs on
   * @param expiresAt when it stops being accepted
   */
  public PasskeyCeremony(UUID userId, byte[] challenge, String origin, Instant expiresAt) {
    this.userId = userId;
    this.challenge = challenge.clone();
    this.origin = Objects.requireNonNull(origin, "origin");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /**
   * The person adding a passkey.
   *
   * @return the user id, or empty for a sign-in
   */
  public Optional<UUID> getUserId() {
    return Optional.ofNullable(userId);
  }

  /**
   * The random bytes the device signs.
   *
   * @return a copy of the challenge
   */
  public byte[] getChallenge() {
    return challenge.clone();
  }

  /**
   * The website the attempt runs on.
   *
   * @return the origin
   */
  public String getOrigin() {
    return origin;
  }

  /**
   * Whether the attempt is still accepted.
   *
   * @param now the time of the check
   * @return true before it expires
   */
  public boolean isOpen(Instant now) {
    return now.isBefore(expiresAt);
  }
}

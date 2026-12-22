package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A single-use OAuth state for connecting a restaurant's existing Stripe account (KAN-220). Only
 * the state value's hash is kept. It belongs to one location and the owner who asked, works once,
 * and expires.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "payment_connect_states")
public class ConnectState extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  private Instant usedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected ConnectState() {}

  /**
   * Issues a state.
   *
   * @param locationId the location to connect
   * @param userId the owner who asked
   * @param tokenHash the SHA-256 hash of the value the owner's browser carries
   * @param expiresAt when it stops working
   */
  public ConnectState(UUID locationId, UUID userId, String tokenHash, Instant expiresAt) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.userId = Objects.requireNonNull(userId, "userId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /**
   * Uses the state up, when it is the one this location and owner were given and still works.
   *
   * @param location the location the owner is connecting
   * @param user the owner coming back from Stripe
   * @param now the time now
   * @return whether it was valid; it can never be used again either way
   */
  public boolean use(UUID location, UUID user, Instant now) {
    boolean valid =
        usedAt == null
            && locationId.equals(location)
            && userId.equals(user)
            && now.isBefore(expiresAt);
    if (usedAt == null) {
      usedAt = now;
    }
    return valid;
  }

  /**
   * Gives a used state back, when Stripe could not be reached to exchange its code, so the owner
   * can try the same answer again before the state expires.
   */
  public void release() {
    usedAt = null;
  }

  /**
   * When it stops working.
   *
   * @return the time
   */
  public Instant getExpiresAt() {
    return expiresAt;
  }
}

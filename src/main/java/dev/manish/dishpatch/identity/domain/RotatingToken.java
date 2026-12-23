package dev.manish.dishpatch.identity.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** A stored refresh token that rotates within a family: a tenant user's or an operator's. */
public interface RotatingToken {

  /**
   * Who the token signs in.
   *
   * @return the user or operator id
   */
  UUID getSubjectId();

  /**
   * The session the token belongs to.
   *
   * @return the family id
   */
  UUID getFamilyId();

  /**
   * When it stops working.
   *
   * @return the expiry time
   */
  Instant getExpiresAt();

  /**
   * When the whole session family stops, however actively it refreshes (KAN-250).
   *
   * @return the family's absolute expiry time
   */
  Instant getFamilyExpiresAt();

  /**
   * When it was exchanged for the next one.
   *
   * @return the time, or empty while unused
   */
  Optional<Instant> getUsedAt();

  /**
   * When its session was ended.
   *
   * @return the time, or empty while live
   */
  Optional<Instant> getRevokedAt();

  /**
   * Marks it exchanged.
   *
   * @param when the time of the exchange
   */
  void markUsed(Instant when);
}

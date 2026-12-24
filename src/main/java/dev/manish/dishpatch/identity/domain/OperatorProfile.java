package dev.manish.dishpatch.identity.domain;

import java.time.Instant;
import java.util.Optional;

/**
 * An operator as the console shows them (KAN-321): the account, and what their lock, authenticator
 * and session say at one moment.
 *
 * @param operator the account
 * @param asOf the moment
 * @param authenticatorSetUp whether they confirmed an authenticator app
 * @param signedIn whether they have a session that can still be refreshed
 */
public record OperatorProfile(
    Operator operator, Instant asOf, boolean authenticatorSetUp, boolean signedIn) {

  /**
   * Until when sign-in is refused.
   *
   * @return the time, or empty while they are not locked
   */
  public Optional<Instant> lockedUntil() {
    return operator.getLockedUntil().filter(asOf::isBefore);
  }
}

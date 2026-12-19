package dev.manish.dishpatch.identity.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A user confirmed a new email address. Published when the user is saved, inside the transaction
 * that saved the change, so the old address is told only when the change commits.
 *
 * @param userId the user
 */
public record EmailChanged(UUID userId) {

  /**
   * Checks the user is present.
   *
   * @param userId the user
   */
  public EmailChanged {
    Objects.requireNonNull(userId, "userId");
  }
}

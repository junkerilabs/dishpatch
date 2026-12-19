package dev.manish.dishpatch.identity.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A user's password, roles or status changed, so every session signed in before the change must
 * end. Published when the changed user is saved through its repository.
 *
 * @param userId the user whose access changed
 */
public record UserAccessChanged(UUID userId) {

  /**
   * Checks the user id is present.
   *
   * @param userId the user whose access changed
   */
  public UserAccessChanged {
    Objects.requireNonNull(userId, "userId");
  }
}

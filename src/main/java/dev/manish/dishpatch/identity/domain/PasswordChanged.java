package dev.manish.dishpatch.identity.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A user's password was changed by the user or by a reset link, not merely rehashed. Published when
 * the changed user is saved through its repository, together with {@link UserAccessChanged}.
 *
 * @param userId the user whose password changed
 */
public record PasswordChanged(UUID userId) {

  /**
   * Checks the user id is present.
   *
   * @param userId the user whose password changed
   */
  public PasswordChanged {
    Objects.requireNonNull(userId, "userId");
  }
}

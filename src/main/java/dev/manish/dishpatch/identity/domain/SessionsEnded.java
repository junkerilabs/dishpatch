package dev.manish.dishpatch.identity.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Every session of a user was ended at once, because they asked for it or because their password,
 * second step, roles or status changed. Whatever else acts in their name ends with it.
 *
 * @param userId the user
 */
public record SessionsEnded(UUID userId) {

  /** Requires the user. */
  public SessionsEnded {
    Objects.requireNonNull(userId, "userId");
  }
}

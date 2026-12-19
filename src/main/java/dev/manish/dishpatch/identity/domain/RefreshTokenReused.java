package dev.manish.dishpatch.identity.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A refresh token that had already been exchanged was presented again after the grace window, so it
 * may have been stolen and its whole session was ended. The security audit log records it.
 *
 * @param userId the user the session belonged to
 * @param familyId the session that was ended
 */
public record RefreshTokenReused(UUID userId, UUID familyId) {

  /**
   * Checks both ids are present.
   *
   * @param userId the user the session belonged to
   * @param familyId the session that was ended
   */
  public RefreshTokenReused {
    Objects.requireNonNull(userId, "userId");
    Objects.requireNonNull(familyId, "familyId");
  }
}

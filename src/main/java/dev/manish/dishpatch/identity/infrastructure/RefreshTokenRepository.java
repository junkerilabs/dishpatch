package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.RefreshToken;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves refresh tokens. */
public interface RefreshTokenRepository extends Repository<RefreshToken, UUID> {

  /**
   * Saves a new or changed token.
   *
   * @param token the token
   * @return the saved token
   */
  RefreshToken save(RefreshToken token);

  /**
   * Finds the token a client presented.
   *
   * @param tokenHash the SHA-256 hash of the presented value
   * @return the token, or empty when no token has that hash
   */
  Optional<RefreshToken> findByTokenHash(String tokenHash);

  /**
   * Finds the token a client presented and locks its row until the transaction ends, so two
   * refreshes with the same token, such as from two browser tabs, run one after the other.
   *
   * @param tokenHash the SHA-256 hash of the presented value
   * @return the token, or empty when no token has that hash
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<RefreshToken> findLockedByTokenHash(String tokenHash);

  /**
   * Ends one session: revokes every token in the family that is not revoked yet.
   *
   * @param familyId the session
   * @param now the time of revocation
   * @return how many tokens were revoked
   */
  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now"
          + " where t.familyId = :familyId and t.revokedAt is null")
  int revokeFamily(UUID familyId, Instant now);

  /**
   * Ends every session of a user.
   *
   * @param userId the user
   * @param now the time of revocation
   * @return how many tokens were revoked
   */
  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now"
          + " where t.userId = :userId and t.revokedAt is null")
  int revokeAllForUser(UUID userId, Instant now);
}

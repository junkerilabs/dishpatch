package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads, saves and removes password reset tokens. */
public interface PasswordResetTokenRepository extends Repository<PasswordResetToken, UUID> {

  /**
   * Saves a new or changed token.
   *
   * @param token the token
   * @return the saved token
   */
  PasswordResetToken save(PasswordResetToken token);

  /**
   * Finds the token a user presented.
   *
   * @param tokenHash the SHA-256 hash of the presented value
   * @return the token, or empty when no token has that hash
   */
  Optional<PasswordResetToken> findByTokenHash(String tokenHash);

  /**
   * Removes tokens that can no longer be used, in one statement, for the nightly cleanup.
   *
   * @param cutoff tokens that expired before this time are removed
   * @return the number of rows removed
   */
  @Modifying
  @Query("delete from PasswordResetToken t where t.expiresAt < :cutoff")
  int deleteExpiredBefore(Instant cutoff);
}

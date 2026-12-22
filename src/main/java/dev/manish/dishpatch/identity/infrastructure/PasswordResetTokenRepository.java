package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves password reset tokens. */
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
   * Finds whose token a user presented, without loading the token. A reset reads this before it
   * locks the user, so the locked read that follows loads the token fresh rather than returning a
   * copy that another transaction may have spent while this one waited.
   *
   * @param tokenHash the SHA-256 hash of the presented value
   * @return the token's user, or empty when no token has that hash
   */
  @Query("select t.userId from PasswordResetToken t where t.tokenHash = :tokenHash")
  Optional<UUID> findUserIdByTokenHash(@Param("tokenHash") String tokenHash);

  /**
   * Finds the token a user presented and locks its row until the transaction ends, so two resets
   * with the same token cannot both use it.
   *
   * @param tokenHash the SHA-256 hash of the presented value
   * @return the token, or empty when no token has that hash
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<PasswordResetToken> findLockedByTokenHash(String tokenHash);

  /**
   * Counts the tokens of one purpose issued to a user since a time, to cap invitation resends
   * (KAN-252).
   *
   * @param userId the user
   * @param purpose what the tokens are for
   * @param since the start of the window
   * @return the number of tokens created after {@code since}
   */
  long countByUserIdAndPurposeAndCreatedAtAfter(
      UUID userId, PasswordResetTokenPurpose purpose, Instant since);

  /**
   * Counts the tokens of one purpose issued in the tenant since a time, to cap invitation emails
   * (KAN-252).
   *
   * @param purpose what the tokens are for
   * @param since the start of the window
   * @return the number of tokens created after {@code since}
   */
  long countByPurposeAndCreatedAtAfter(PasswordResetTokenPurpose purpose, Instant since);

  /**
   * Spends every unused token of one purpose of a user, so only the newest link of that purpose, or
   * none after a reset, works. The other purpose's links keep working (KAN-251).
   *
   * @param userId the user
   * @param purpose what the tokens are for
   * @param now the time to record as their use
   * @return the number of tokens spent
   */
  @Modifying(flushAutomatically = true)
  @Query(
      "update PasswordResetToken t set t.usedAt = :now"
          + " where t.userId = :userId and t.purpose = :purpose and t.usedAt is null")
  int spendUnusedForUser(UUID userId, PasswordResetTokenPurpose purpose, Instant now);
}

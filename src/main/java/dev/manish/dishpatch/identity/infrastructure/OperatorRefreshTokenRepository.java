package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OperatorRefreshToken;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Platform operators' refresh tokens (KAN-154), kept apart from tenant users' tokens. */
public interface OperatorRefreshTokenRepository extends Repository<OperatorRefreshToken, UUID> {

  /**
   * Saves a token.
   *
   * @param token the token
   * @return the saved token
   */
  OperatorRefreshToken save(OperatorRefreshToken token);

  /**
   * Finds a token by its hash and locks it, so two exchanges of one token cannot both succeed.
   *
   * @param tokenHash the SHA-256 hash, in hex
   * @return the token, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<OperatorRefreshToken> findLockedByTokenHash(String tokenHash);

  /**
   * The operator of a token written without the second-step mark, by code from before that step
   * (KAN-244).
   *
   * @param tokenHash the SHA-256 hash, in hex
   * @return the operator, or empty for a marked or unknown token
   */
  @Query(
      """
      select t.operatorId from OperatorRefreshToken t
      where t.tokenHash = :tokenHash and t.secondStepPassed = false
      """)
  Optional<UUID> findOperatorIdOfUnmarkedToken(String tokenHash);

  /**
   * The operator of a token, whether or not it still works.
   *
   * @param tokenHash the SHA-256 hash, in hex
   * @return the operator, or empty for an unknown token
   */
  @Query("select t.operatorId from OperatorRefreshToken t where t.tokenHash = :tokenHash")
  Optional<UUID> findOperatorIdByTokenHash(String tokenHash);

  /**
   * When a family's session started, as its tokens carry it (KAN-242).
   *
   * @param familyId the family
   * @return the start, or empty for an unknown family or one written by older code
   */
  @Query("select max(t.sessionStartedAt) from OperatorRefreshToken t where t.familyId = :familyId")
  Optional<Instant> findSessionStartOfFamily(UUID familyId);

  /**
   * Whether a family has any token yet, which tells a rotation from a new session.
   *
   * @param familyId the family
   * @return true once the family's first token is stored
   */
  boolean existsByFamilyId(UUID familyId);

  /**
   * Revokes every live token in a family.
   *
   * @param familyId the family
   * @param now the time of the revocation
   * @return how many were revoked
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update OperatorRefreshToken t set t.revokedAt = :now
      where t.familyId = :familyId and t.revokedAt is null
      """)
  int revokeFamily(UUID familyId, Instant now);

  /**
   * Revokes every live token of an operator.
   *
   * @param operatorId the operator
   * @param now the time of the revocation
   * @return how many were revoked
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update OperatorRefreshToken t set t.revokedAt = :now
      where t.operatorId = :operatorId and t.revokedAt is null
      """)
  int revokeAllForOperator(UUID operatorId, Instant now);

  /**
   * Which of some operators have a live session (KAN-321): one whose newest refresh token was
   * neither used, revoked nor expired.
   *
   * @param operatorIds the operators
   * @param now the time sessions are checked against
   * @return those signed in
   */
  @BoundedResult("at most the operators asked for, one page of them")
  @Query(
      """
      select distinct t.operatorId from OperatorRefreshToken t
      where t.operatorId in :operatorIds and t.secondStepPassed = true
        and t.usedAt is null and t.revokedAt is null and t.expiresAt > :now
        and (t.familyExpiresAt is null or t.familyExpiresAt > :now)
      """)
  Set<UUID> findSignedInOperatorIds(Collection<UUID> operatorIds, Instant now);
}

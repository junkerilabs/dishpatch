package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OperatorRefreshToken;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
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
   * Whether a family has any token yet; it has none while its session is being started.
   *
   * @param familyId the family
   * @return true once the family has a token
   */
  boolean existsByFamilyId(UUID familyId);

  /**
   * Whether a family was started after both sign-in steps (KAN-244).
   *
   * @param familyId the family
   * @return true when any of its tokens is marked as having passed the second step
   */
  boolean existsByFamilyIdAndSecondStepPassedTrue(UUID familyId);

  /**
   * When a family's session started: when its first token was issued, right after the operator
   * entered their authenticator code.
   *
   * @param familyId the family
   * @return the start, or empty for an unknown family
   */
  @Query("select min(t.createdAt) from OperatorRefreshToken t where t.familyId = :familyId")
  Optional<Instant> findStartOfFamily(UUID familyId);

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
}

package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorProfile;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Platform operators' accounts (KAN-154). */
public interface OperatorRepository extends Repository<Operator, UUID> {

  /**
   * Saves an operator and writes it now, so a taken email is reported here.
   *
   * @param operator the operator
   * @return the saved operator
   */
  Operator saveAndFlush(Operator operator);

  /**
   * Finds an operator.
   *
   * @param id the operator id
   * @return the operator, or empty
   */
  Optional<Operator> findById(UUID id);

  /**
   * Finds an operator by the email they sign in with.
   *
   * @param email the normalized email
   * @return the operator, or empty
   */
  Optional<Operator> findByEmail(String email);

  /**
   * Finds an operator by email and locks the row until the transaction ends, so two wrong passwords
   * at once both count.
   *
   * @param email the normalized email
   * @return the operator, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Operator> findLockedByEmail(String email);

  /**
   * Finds an operator and locks the row until the transaction ends.
   *
   * @param id the operator id
   * @return the operator, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Operator> findLockedById(UUID id);

  /**
   * Finds an operator by their invitation link (KAN-321).
   *
   * @param invitationTokenHash the SHA-256 hash of the link's token, in hex
   * @return the operator, or empty when no open invitation has that token
   */
  Optional<Operator> findByInvitationTokenHash(String invitationTokenHash);

  /**
   * Finds an operator by their invitation link and locks the row until the transaction ends, so a
   * link used twice at once sets one password.
   *
   * @param invitationTokenHash the SHA-256 hash of the link's token, in hex
   * @return the operator, or empty when no open invitation has that token
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Operator> findLockedByInvitationTokenHash(String invitationTokenHash);

  /**
   * Finds the operators with a status and role, such as the active admins a security alert goes to.
   *
   * @param status the status
   * @param role the role
   * @return the operators, in no particular order
   */
  @BoundedResult("the platform has a handful of operators")
  List<Operator> findByStatusAndRole(UserStatus status, OperatorRole role);

  /**
   * Whether any operator exists, for setting up the first one.
   *
   * @return {@code true} when there is at least one
   */
  boolean existsBy();

  /**
   * The token version of an active operator, read on every authenticated request (KAN-249), so only
   * the two columns the check needs are loaded.
   *
   * @param id the operator
   * @return the version, or empty for a missing or disabled operator
   */
  @Query(
      """
      select o.tokenVersion from Operator o
      where o.id = :id and o.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE\
      """)
  Optional<Long> findActiveTokenVersion(@Param("id") UUID id);

  /**
   * Pages operators with whether each is locked, has an authenticator and has a live session
   * (KAN-321), all in one query. A live session is one whose newest refresh token was neither used,
   * revoked nor expired.
   *
   * @param id only this operator, or {@code null} for all
   * @param now the time locks and sessions are checked against
   * @param pageable the page, with its order
   * @return one page of operators
   */
  @Query(
      value =
          """
          select new dev.manish.dishpatch.identity.domain.OperatorProfile(
            o,
            case when o.lockedUntil > :now then o.lockedUntil end,
            case when exists (
              select 1 from OperatorTotpEnrolment e
              where e.operatorId = o.id and e.confirmedAt is not null) then true else false end,
            case when exists (
              select 1 from OperatorRefreshToken t
              where t.operatorId = o.id and t.secondStepPassed = true
                and t.usedAt is null and t.revokedAt is null and t.expiresAt > :now
                and (t.familyExpiresAt is null or t.familyExpiresAt > :now))
              then true else false end)
          from Operator o
          where (:id is null or o.id = :id)
          """,
      countQuery = "select count(o) from Operator o where (:id is null or o.id = :id)")
  Page<OperatorProfile> findProfiles(UUID id, Instant now, Pageable pageable);
}

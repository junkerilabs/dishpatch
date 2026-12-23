package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OperatorPasswordStep;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Operators' password-step attempts (KAN-245). */
public interface OperatorPasswordStepRepository extends Repository<OperatorPasswordStep, UUID> {

  /**
   * Saves a new attempt and writes it now, so its id can go into the token.
   *
   * @param step the attempt
   * @return the saved attempt
   */
  OperatorPasswordStep saveAndFlush(OperatorPasswordStep step);

  /**
   * Spends an attempt, if it is this operator's, unspent and unexpired. One statement, so two uses
   * of one token cannot both pass.
   *
   * @param id the attempt the token names
   * @param operatorId the operator the token names
   * @param now the time of the use
   * @return 1 when this use spent it, 0 when it was spent, expired or another operator's
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update OperatorPasswordStep s set s.usedAt = :now
      where s.id = :id and s.operatorId = :operatorId and s.usedAt is null and s.expiresAt > :now\
      """)
  int spend(UUID id, UUID operatorId, Instant now);

  /**
   * Whether an attempt is still usable, without spending it: a wrong code must not spend it, so the
   * operator can try again until the lockout or the expiry.
   *
   * @param id the attempt the token names
   * @param operatorId the operator the token names
   * @param now the time of the check
   * @return true while it is unspent and unexpired
   */
  @Query(
      """
      select count(s) > 0 from OperatorPasswordStep s
      where s.id = :id and s.operatorId = :operatorId and s.usedAt is null and s.expiresAt > :now\
      """)
  boolean isUsable(UUID id, UUID operatorId, Instant now);

  /**
   * Spends every unspent attempt of an operator, so a new sign-in leaves no earlier token usable.
   *
   * @param operatorId the operator
   * @param now the time to record
   * @return how many were spent
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update OperatorPasswordStep s set s.usedAt = :now"
          + " where s.operatorId = :operatorId and s.usedAt is null")
  int spendAllForOperator(UUID operatorId, Instant now);
}

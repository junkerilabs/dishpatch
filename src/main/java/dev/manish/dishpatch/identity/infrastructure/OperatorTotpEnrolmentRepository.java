package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OperatorTotpEnrolment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Operators' authenticator apps (KAN-199). */
public interface OperatorTotpEnrolmentRepository extends Repository<OperatorTotpEnrolment, UUID> {

  /**
   * Saves an enrolment.
   *
   * @param enrolment the enrolment
   * @return the saved enrolment
   */
  OperatorTotpEnrolment save(OperatorTotpEnrolment enrolment);

  /**
   * Every enrolment, for re-encryption after a key rotation. Operators are few.
   *
   * @return the enrolments
   */
  @BoundedResult("one row per platform operator, a handful of people")
  List<OperatorTotpEnrolment> findAll();

  /**
   * Finds an operator's enrolment, confirmed or not.
   *
   * @param operatorId the operator
   * @return the enrolment, or empty
   */
  Optional<OperatorTotpEnrolment> findByOperatorId(UUID operatorId);

  /**
   * Whether an operator has a confirmed authenticator.
   *
   * @param operatorId the operator
   * @return true once confirmed
   */
  boolean existsByOperatorIdAndConfirmedAtIsNotNull(UUID operatorId);

  /**
   * Records that a code for a step was accepted, if no code for that step or a later one was.
   *
   * @param operatorId the operator
   * @param step the code's 30-second step
   * @return 1 when the code is accepted now, 0 when it, or a newer one, was used already
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update OperatorTotpEnrolment e set e.lastUsedStep = :step
      where e.operatorId = :operatorId
      and (e.lastUsedStep is null or e.lastUsedStep < :step)\
      """)
  int useStep(UUID operatorId, long step);

  /**
   * Stores a secret encrypted with another key, only while the row still holds the ciphertext the
   * key rotation read. Only that column is written, so a rotation never puts back an older secret,
   * an older confirmation or an older last used step.
   *
   * @param id the enrolment
   * @param oldCiphertext the ciphertext the rotation read
   * @param newCiphertext the same secret, encrypted with the primary key
   * @return 1 when stored, 0 when the row changed or is gone and the next rotation moves it
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update OperatorTotpEnrolment e set e.secretCiphertext = :newCiphertext
      where e.id = :id and e.secretCiphertext = :oldCiphertext\
      """)
  int reencrypt(UUID id, String oldCiphertext, String newCiphertext);

  /**
   * Removes an operator's authenticator, for a reset.
   *
   * @param operatorId the operator
   * @return how many were removed
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from OperatorTotpEnrolment e where e.operatorId = :operatorId")
  int deleteByOperatorId(UUID operatorId);

  /**
   * Forgets the last used step of an enrolment whose secret was just replaced (KAN-246), in one
   * statement like the update that moves it forward.
   *
   * @param id the enrolment
   * @return the rows changed
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update OperatorTotpEnrolment e set e.lastUsedStep = null where e.id = :id")
  int clearLastUsedStep(UUID id);

  /**
   * Which of some operators have a confirmed authenticator (KAN-321).
   *
   * @param operatorIds the operators
   * @return those with one
   */
  @BoundedResult("at most the operators asked for, one page of them")
  @Query(
      """
      select e.operatorId from OperatorTotpEnrolment e
      where e.operatorId in :operatorIds and e.confirmedAt is not null
      """)
  Set<UUID> findOperatorIdsWithAuthenticator(Collection<UUID> operatorIds);
}

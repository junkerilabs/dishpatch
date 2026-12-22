package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OperatorRecoveryCode;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Operators' one-time recovery codes (KAN-199). */
public interface OperatorRecoveryCodeRepository extends Repository<OperatorRecoveryCode, UUID> {

  /**
   * Saves codes.
   *
   * @param codes the codes
   * @return the saved codes
   */
  @BoundedResult("an operator has ten recovery codes")
  List<OperatorRecoveryCode> saveAll(Iterable<OperatorRecoveryCode> codes);

  /**
   * An operator's codes that are still unused.
   *
   * @param operatorId the operator
   * @return the codes
   */
  @BoundedResult("an operator has ten recovery codes")
  @Query(
      "select c from OperatorRecoveryCode c where c.operatorId = :operatorId and c.usedAt is null")
  List<OperatorRecoveryCode> findUnused(UUID operatorId);

  /**
   * Marks a code used, if it still is unused.
   *
   * @param id the code
   * @param now the time
   * @return 1 when the code is used now, 0 when it was used already
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update OperatorRecoveryCode c set c.usedAt = :now where c.id = :id and c.usedAt is null")
  int use(UUID id, Instant now);

  /**
   * Removes all of an operator's codes, before new ones are issued or on a reset.
   *
   * @param operatorId the operator
   * @return how many were removed
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from OperatorRecoveryCode c where c.operatorId = :operatorId")
  int deleteByOperatorId(UUID operatorId);
}

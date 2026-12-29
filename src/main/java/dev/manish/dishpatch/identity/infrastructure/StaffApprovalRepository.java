package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.StaffApproval;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads and writes the current tenant's approvals. */
public interface StaffApprovalRepository extends Repository<StaffApproval, UUID> {

  /**
   * Saves an approval and writes it now, so its id can go into the answer.
   *
   * @param approval the approval
   * @return the saved approval
   */
  StaffApproval saveAndFlush(StaffApproval approval);

  /**
   * An approval, locked until the transaction ends, so two requests cannot both use it.
   *
   * @param id the approval
   * @return the approval, used or not, or empty when there is none
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<StaffApproval> findById(UUID id);
}

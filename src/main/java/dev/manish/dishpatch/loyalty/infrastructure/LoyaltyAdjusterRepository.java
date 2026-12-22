package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LoyaltyAdjuster;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads, saves and locks the current tenant's rows for staff who adjust points (KAN-261). */
public interface LoyaltyAdjusterRepository extends Repository<LoyaltyAdjuster, UUID> {

  /**
   * Saves a new row and writes it at once, so a second row for one member of staff fails here.
   *
   * @param adjuster the row
   * @return the saved row
   */
  LoyaltyAdjuster saveAndFlush(LoyaltyAdjuster adjuster);

  /**
   * Finds a member of staff's row without locking it.
   *
   * @param staffId the member of staff
   * @return the row, or empty before their first adjustment
   */
  Optional<LoyaltyAdjuster> findByStaffId(UUID staffId);

  /**
   * Finds a member of staff's row and locks it until the transaction ends.
   *
   * @param staffId the member of staff
   * @return the row, or empty before their first adjustment
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<LoyaltyAdjuster> findLockedByStaffId(UUID staffId);
}

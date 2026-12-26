package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.PasskeyCeremony;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Attempts to add or use a passkey (KAN-190). */
public interface PasskeyCeremonyRepository extends Repository<PasskeyCeremony, UUID> {

  /**
   * Saves a new attempt.
   *
   * @param ceremony the attempt
   * @return the saved attempt
   */
  PasskeyCeremony save(PasskeyCeremony ceremony);

  /**
   * Finds an attempt, locked until the transaction ends, so only one answer uses it.
   *
   * @param id the attempt
   * @return the attempt, or empty once it was answered
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from PasskeyCeremony c where c.id = :id")
  Optional<PasskeyCeremony> findLockedById(UUID id);

  /**
   * Removes an attempt that was answered.
   *
   * @param ceremony the attempt
   */
  void delete(PasskeyCeremony ceremony);
}

package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.EmailChange;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves email change requests (KAN-63). */
public interface EmailChangeRepository extends Repository<EmailChange, UUID> {

  /**
   * Saves a new or changed request.
   *
   * @param change the request
   * @return the saved request
   */
  EmailChange save(EmailChange change);

  /**
   * Finds the request a confirmation link names, and locks its row until the transaction ends, so
   * two confirmations with the same link cannot both use it.
   *
   * @param tokenHash the SHA-256 hash of the presented token
   * @return the request, or empty when no request has that hash
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<EmailChange> findLockedByTokenHash(String tokenHash);

  /**
   * The user's newest request that is not confirmed yet, for its email.
   *
   * @param userId the user
   * @return the request, or empty when none waits
   */
  Optional<EmailChange> findFirstByUserIdAndUsedAtIsNullOrderByCreatedAtDesc(UUID userId);

  /**
   * The user's newest confirmed change, to tell the old address.
   *
   * @param userId the user
   * @return the change, or empty when none was confirmed or it was cleaned up
   */
  Optional<EmailChange> findFirstByUserIdAndUsedAtIsNotNullOrderByUsedAtDesc(UUID userId);

  /**
   * Removes the user's requests that are not confirmed, so only the newest request, or none after a
   * confirmation, can be used.
   *
   * @param userId the user
   * @return the number of requests removed
   */
  @Modifying(flushAutomatically = true)
  @Query("delete from EmailChange c where c.userId = :userId and c.usedAt is null")
  int deletePendingForUser(UUID userId);
}

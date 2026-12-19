package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.AuditEntry;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Appends to and reads the security audit log. There is no update or delete on purpose. */
public interface AuditEntryRepository extends Repository<AuditEntry, UUID> {

  /**
   * Appends an entry.
   *
   * @param entry the new entry
   * @return the saved entry
   */
  AuditEntry save(AuditEntry entry);

  /**
   * Pages the current tenant's entries in a time range, optionally for one action or one actor.
   *
   * @param action only this action, or {@code null} for all
   * @param actorId only this actor, or {@code null} for all
   * @param from the earliest time, inclusive
   * @param to the latest time, exclusive
   * @param pageable the page, with its order
   * @return one page of entries
   */
  @Query(
      """
      select e from AuditEntry e
      where (:action is null or e.action = :action)
        and (:actorId is null or e.actorId = :actorId)
        and e.createdAt >= :from and e.createdAt < :to
      """)
  Page<AuditEntry> search(String action, UUID actorId, Instant from, Instant to, Pageable pageable);
}

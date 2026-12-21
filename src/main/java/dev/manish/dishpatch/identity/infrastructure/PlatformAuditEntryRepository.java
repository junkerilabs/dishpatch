package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.PlatformAuditEntry;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** Appends to and reads the platform audit log. There is no update or delete on purpose. */
public interface PlatformAuditEntryRepository extends Repository<PlatformAuditEntry, UUID> {

  /**
   * Appends an entry.
   *
   * @param entry the new entry
   * @return the saved entry
   */
  PlatformAuditEntry save(PlatformAuditEntry entry);

  /**
   * Pages the entries about one thing.
   *
   * @param targetId the target's id
   * @param pageable the page, with its order
   * @return one page of entries
   */
  Page<PlatformAuditEntry> findByTargetId(String targetId, Pageable pageable);
}

package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Adds rows to the current tenant's points ledger and finds them by their unique key. */
public interface LedgerEntryRepository extends Repository<LedgerEntry, UUID> {

  /**
   * Adds a row and writes it at once, so a duplicate key fails here rather than at commit.
   *
   * @param entry the new row
   * @return the saved row
   */
  LedgerEntry saveAndFlush(LedgerEntry entry);

  /**
   * Finds a row by id.
   *
   * @param id the row's id
   * @return the row, or empty when the current tenant has none with that id
   */
  Optional<LedgerEntry> findById(UUID id);

  /**
   * Finds the row with a unique key (V400), to answer a repeated posting with the first row.
   *
   * @param key the key
   * @return the row, or empty when nothing was posted with that key
   */
  default Optional<LedgerEntry> findByKey(LedgerPosting.Key key) {
    return findByKey(key.source(), key.sourceId(), key.type(), key.sourceKey());
  }

  /**
   * Finds the row with a unique key, given as its parts.
   *
   * @param source what caused the row
   * @param sourceId the id of the record that caused it
   * @param type the kind of change
   * @param sourceKey the key that tells rows of one type from one source apart
   * @return the row, or empty when nothing was posted with that key
   */
  @Query(
      """
      select e from LedgerEntry e
       where e.sourceType = :source and e.sourceId = :sourceId
         and e.entryType = :type and e.sourceKey = :sourceKey
      """)
  Optional<LedgerEntry> findByKey(
      @Param("source") LedgerEntry.Source source,
      @Param("sourceId") UUID sourceId,
      @Param("type") LedgerEntry.Type type,
      @Param("sourceKey") String sourceKey);
}

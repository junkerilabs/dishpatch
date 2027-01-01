package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.DiningTable;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the tables of each location. */
public interface DiningTableRepository extends Repository<DiningTable, UUID> {

  /**
   * Saves a table and writes it now.
   *
   * @param table the table
   * @return the saved row
   */
  DiningTable saveAndFlush(DiningTable table);

  /**
   * The tables a location has now, in order.
   *
   * @param locationId the location
   * @return the tables that were not removed
   */
  @BoundedResult("a location has at most 300 tables")
  List<DiningTable> findByLocationIdAndArchivedAtIsNullOrderBySortOrderAsc(UUID locationId);

  /**
   * One table, also one that was removed.
   *
   * @param id the table
   * @param locationId its location
   * @return the table, or empty when the location never had it
   */
  Optional<DiningTable> findByIdAndLocationId(UUID id, UUID locationId);
}

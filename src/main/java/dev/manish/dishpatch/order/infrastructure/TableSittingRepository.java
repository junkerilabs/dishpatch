package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.TableSitting;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves who sits at the current tenant's tables without an order. */
public interface TableSittingRepository extends Repository<TableSitting, UUID> {

  /**
   * Saves a table that was taken or changed, and writes it now.
   *
   * @param sitting the table
   * @return the saved one
   */
  TableSitting saveAndFlush(TableSitting sitting);

  /** Writes what was freed now, so that the table can be taken again. */
  void flush();

  /**
   * Frees a table.
   *
   * @param sitting the table
   */
  void delete(TableSitting sitting);

  /**
   * One table.
   *
   * @param tableId the table
   * @return it, or empty when nobody sits there without an order
   */
  Optional<TableSitting> findByTableId(UUID tableId);

  /**
   * The tables that stand with one.
   *
   * @param joinedTableId that table
   * @return them
   */
  @BoundedResult("the tables of one location, at most 300")
  List<TableSitting> findByJoinedTableId(UUID joinedTableId);

  /**
   * Every taken table of a location.
   *
   * @param locationId the location
   * @return them, the longest taken first
   */
  @BoundedResult("the tables of one location, at most 300")
  List<TableSitting> findByLocationIdOrderBySeatedAtAscIdAsc(UUID locationId);
}

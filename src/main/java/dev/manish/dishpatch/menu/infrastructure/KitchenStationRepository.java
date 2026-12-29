package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.KitchenStation;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the stations of each location's kitchen. */
public interface KitchenStationRepository extends Repository<KitchenStation, UUID> {

  /**
   * Saves a station and writes it now.
   *
   * @param station the station
   * @return the saved row
   */
  KitchenStation saveAndFlush(KitchenStation station);

  /**
   * The stations a location has now, in order.
   *
   * @param locationId the location
   * @return the stations that were not removed
   */
  @BoundedResult("a kitchen has at most 30 stations")
  List<KitchenStation> findByLocationIdAndArchivedAtIsNullOrderBySortOrderAsc(UUID locationId);
}

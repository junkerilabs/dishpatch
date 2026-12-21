package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.LocationSubscription;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The bound tenant's location billing records. */
public interface LocationSubscriptionRepository extends Repository<LocationSubscription, UUID> {

  /**
   * Saves a record and writes it now, so its version is known.
   *
   * @param subscription the record
   * @return the saved record
   */
  LocationSubscription saveAndFlush(LocationSubscription subscription);

  /**
   * A location's billing record.
   *
   * @param locationId the location
   * @return the record, or empty when it has none
   */
  Optional<LocationSubscription> findByLocationId(UUID locationId);

  /**
   * The billing records of several locations.
   *
   * @param locationIds the locations
   * @return at most one record per location
   */
  @BoundedResult("at most one record per location asked for, one page of locations at a time")
  List<LocationSubscription> findByLocationIdIn(Collection<UUID> locationIds);
}

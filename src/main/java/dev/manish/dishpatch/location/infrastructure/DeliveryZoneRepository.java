package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves delivery zones in the current tenant. */
public interface DeliveryZoneRepository extends Repository<DeliveryZone, UUID> {

  /**
   * Saves a new or changed zone and writes it now.
   *
   * @param zone the zone
   * @return the saved zone with its new version
   */
  DeliveryZone saveAndFlush(DeliveryZone zone);

  /**
   * One zone of a location.
   *
   * @param id the zone id
   * @param locationId the location, so a zone is only reached through its own location
   * @return the zone, or empty when the location has no such zone
   */
  Optional<DeliveryZone> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * A location's zones by name.
   *
   * @param locationId the location
   * @return the zones
   */
  @BoundedResult("a location has at most DeliveryZone.MAX_PER_LOCATION zones")
  List<DeliveryZone> findByLocationIdOrderByName(UUID locationId);

  /**
   * Zones by id, in no order.
   *
   * @param ids the zone ids
   * @return the zones found
   */
  @BoundedResult("callers pass the ids of one location's zones")
  List<DeliveryZone> findByIdIn(Collection<UUID> ids);

  /**
   * How many zones a location has.
   *
   * @param locationId the location
   * @return the count
   */
  long countByLocationId(UUID locationId);

  /**
   * Removes a zone.
   *
   * @param zone the zone
   */
  void delete(DeliveryZone zone);
}

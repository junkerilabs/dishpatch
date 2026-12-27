package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's own printer brokers (KAN-210). */
public interface LocationBrokerRepository extends Repository<LocationBroker, UUID> {

  /**
   * Saves a broker and writes it now, so it carries its new version.
   *
   * @param broker the broker
   * @return the saved broker
   */
  LocationBroker saveAndFlush(LocationBroker broker);

  /**
   * Reads a location's own broker.
   *
   * @param locationId the location
   * @return the broker, or empty when the location prints through the platform's
   */
  Optional<LocationBroker> findByLocationId(UUID locationId);

  /**
   * Reads all of the current tenant's own brokers.
   *
   * @return the brokers
   */
  @BoundedResult("at most one broker per location of one restaurant")
  List<LocationBroker> findAll();

  /**
   * Removes a broker, so its location prints through the platform's again.
   *
   * @param broker the broker
   */
  void delete(LocationBroker broker);
}

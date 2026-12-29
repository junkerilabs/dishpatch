package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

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
   * Reads a location's own broker and locks its row until the transaction ends, so the location
   * doesn't switch while a claim code is made for it. Lock it before the location's printers.
   *
   * @param locationId the location
   * @return the broker, or empty when the location prints through the platform's
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select b from LocationBroker b where b.locationId = :locationId")
  Optional<LocationBroker> lockByLocationId(@Param("locationId") UUID locationId);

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

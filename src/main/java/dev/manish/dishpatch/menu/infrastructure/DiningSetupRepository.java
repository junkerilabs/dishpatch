package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.DiningSetup;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves whether each location serves guests at tables. */
public interface DiningSetupRepository extends Repository<DiningSetup, UUID> {

  /**
   * Saves a setup and writes it now.
   *
   * @param setup the setup
   * @return the saved row
   */
  DiningSetup saveAndFlush(DiningSetup setup);

  /**
   * Finds a location's setup.
   *
   * @param locationId the location
   * @return the setup, or empty when nobody saved one
   */
  Optional<DiningSetup> findByLocationId(UUID locationId);
}

package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.KitchenSetup;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves how each location's kitchen works. */
public interface KitchenSetupRepository extends Repository<KitchenSetup, UUID> {

  /**
   * Saves a setup and writes it now.
   *
   * @param setup the setup
   * @return the saved row
   */
  KitchenSetup saveAndFlush(KitchenSetup setup);

  /**
   * Finds a location's setup.
   *
   * @param locationId the location
   * @return the setup, or empty when nobody saved one
   */
  Optional<KitchenSetup> findByLocationId(UUID locationId);
}

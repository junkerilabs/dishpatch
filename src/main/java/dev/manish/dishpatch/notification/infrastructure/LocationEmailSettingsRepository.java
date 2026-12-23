package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.LocationEmailSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The locations' order email settings (KAN-106), in the bound tenant. */
public interface LocationEmailSettingsRepository extends Repository<LocationEmailSettings, UUID> {

  /**
   * Saves a location's settings.
   *
   * @param settings the settings
   * @return the saved row
   */
  LocationEmailSettings saveAndFlush(LocationEmailSettings settings);

  /**
   * Finds a location's settings.
   *
   * @param locationId the location
   * @return the settings, or empty when the location keeps the defaults
   */
  Optional<LocationEmailSettings> findByLocationId(UUID locationId);
}

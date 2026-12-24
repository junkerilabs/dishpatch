package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.CateringSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's catering settings (KAN-302). */
public interface CateringSettingsRepository extends Repository<CateringSettings, UUID> {

  /**
   * One location's settings.
   *
   * @param locationId the location
   * @return the settings, or empty when it never set any
   */
  Optional<CateringSettings> findByLocationId(UUID locationId);

  /**
   * Saves settings and writes them now, so a unique constraint is checked here.
   *
   * @param settings the settings
   * @return the saved settings
   */
  CateringSettings saveAndFlush(CateringSettings settings);
}

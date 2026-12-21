package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.PrinterSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's printer settings. */
public interface PrinterSettingsRepository extends Repository<PrinterSettings, UUID> {

  /**
   * Saves settings and writes them now, so the returned settings carry their new version.
   *
   * @param settings the settings
   * @return the saved settings
   */
  PrinterSettings saveAndFlush(PrinterSettings settings);

  /**
   * Reads a location's saved settings.
   *
   * @param locationId the location
   * @return the settings, or empty when the location prints with the defaults
   */
  Optional<PrinterSettings> findByLocationId(UUID locationId);
}

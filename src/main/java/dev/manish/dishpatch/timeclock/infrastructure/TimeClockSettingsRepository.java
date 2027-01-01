package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.timeclock.domain.TimeClockSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** How the locations count a week, in the bound tenant. */
public interface TimeClockSettingsRepository extends Repository<TimeClockSettings, UUID> {

  /**
   * Saves a location's settings.
   *
   * @param settings the settings
   * @return the saved row
   */
  TimeClockSettings saveAndFlush(TimeClockSettings settings);

  /**
   * Finds a location's settings.
   *
   * @param locationId the location
   * @return the settings, or empty when the location never set any
   */
  Optional<TimeClockSettings> findByLocationId(UUID locationId);
}

package dev.manish.dishpatch.reservation.infrastructure;

import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The locations' reservation settings, in the bound tenant. */
public interface ReservationSettingsRepository extends Repository<ReservationSettings, UUID> {

  /**
   * Saves a location's settings.
   *
   * @param settings the settings
   * @return the saved row
   */
  ReservationSettings saveAndFlush(ReservationSettings settings);

  /**
   * Finds a location's settings.
   *
   * @param locationId the location
   * @return the settings, or empty when the location never set any
   */
  Optional<ReservationSettings> findByLocationId(UUID locationId);
}

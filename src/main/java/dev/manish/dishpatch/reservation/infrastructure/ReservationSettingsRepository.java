package dev.manish.dishpatch.reservation.infrastructure;

import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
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

  /**
   * Finds a location's settings and locks the row until the transaction ends. Every booking takes
   * this lock before it counts the guests, so two at once cannot both take the last seats.
   *
   * @param locationId the location
   * @return the settings, or empty when the location never set any
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<ReservationSettings> findLockedByLocationId(UUID locationId);
}

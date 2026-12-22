package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's loyalty program settings: one row per tenant. */
public interface LoyaltySettingsRepository extends Repository<LoyaltySettings, UUID> {

  /**
   * Saves new or changed settings.
   *
   * @param settings the settings
   * @return the saved settings
   */
  LoyaltySettings saveAndFlush(LoyaltySettings settings);

  /**
   * The current tenant's settings.
   *
   * @return the settings, or empty when the tenant has none yet
   */
  @Query("select s from LoyaltySettings s")
  Optional<LoyaltySettings> findCurrent();

  /**
   * The current tenant's settings, locked until the transaction ends, so manager adjustments in one
   * restaurant are checked against the daily total one at a time (KAN-261).
   *
   * @return the settings, or empty when the tenant has none yet
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from LoyaltySettings s")
  Optional<LoyaltySettings> findLockedCurrent();
}

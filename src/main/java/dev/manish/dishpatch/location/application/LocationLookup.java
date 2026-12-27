package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.location.infrastructure.ArchivedLocations;
import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers other modules' questions about the current tenant's locations. */
@Service
public class LocationLookup implements Locations {

  private final LocationRepository locations;
  private final CateringSettingsRepository catering;
  private final ArchivedLocations archived;

  /**
   * Creates the lookup.
   *
   * @param locations reads the current tenant's active locations
   * @param catering reads each location's catering settings
   */
  public LocationLookup(
      LocationRepository locations,
      CateringSettingsRepository catering,
      ArchivedLocations archived) {
    this.locations = locations;
    this.catering = catering;
    this.archived = archived;
  }

  @Override
  @Transactional(readOnly = true)
  public boolean isActive(UUID locationId) {
    return locations.existsById(locationId);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean exists(UUID locationId) {
    return isActive(locationId) || archived.contains(locationId);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean offersCatering(UUID locationId) {
    return isActive(locationId)
        && catering
            .findByLocationId(locationId)
            .map(settings -> settings.getRules().enabled())
            .orElse(false);
  }
}

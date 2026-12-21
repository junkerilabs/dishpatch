package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers other modules' questions about the current tenant's locations. */
@Service
public class LocationLookup implements Locations {

  private final LocationRepository locations;

  /**
   * Creates the lookup.
   *
   * @param locations reads the current tenant's active locations
   */
  public LocationLookup(LocationRepository locations) {
    this.locations = locations;
  }

  @Override
  @Transactional(readOnly = true)
  public boolean isActive(UUID locationId) {
    return locations.existsById(locationId);
  }
}

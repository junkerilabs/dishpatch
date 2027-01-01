package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationHours;
import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Answers from the storefront's cached copy of a location, which changes to it evict. */
@Service
public class LocationHoursService implements LocationHours {

  private final PublicLocationCache locations;

  /**
   * Creates the service.
   *
   * @param locations the cached locations, with hours and closures
   */
  public LocationHoursService(PublicLocationCache locations) {
    this.locations = locations;
  }

  @Override
  public Optional<Instant> openSince(UUID locationId, Instant at) {
    return hours(locationId).flatMap(hours -> hours.openSince(at));
  }

  @Override
  public Optional<Instant> lastClosing(UUID locationId, Instant at) {
    return hours(locationId).flatMap(hours -> hours.lastClosing(at));
  }

  private Optional<BusinessHours> hours(UUID locationId) {
    try {
      return Optional.of(locations.get(locationId).hours());
    } catch (DomainException e) {
      if (e.code() == PlatformErrorCode.NOT_FOUND) {
        return Optional.empty();
      }
      throw e;
    }
  }
}

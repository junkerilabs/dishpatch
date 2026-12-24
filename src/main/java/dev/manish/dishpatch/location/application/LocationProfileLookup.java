package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.LocationCurrencies;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/** Looks up location details for other modules (KAN-141). */
public class LocationProfileLookup implements LocationProfiles, LocationCurrencies {

  private final LocationRepository locations;

  /**
   * Creates the lookup.
   *
   * @param locations the location table
   */
  public LocationProfileLookup(LocationRepository locations) {
    this.locations = locations;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<LocationProfile> find(UUID id) {
    // Location is a soft-deleted entity, so Hibernate leaves archived rows out of findById.
    return locations.findById(Objects.requireNonNull(id, "id")).map(LocationProfileLookup::profile);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<String> contactEmail(UUID id) {
    return locations.findById(Objects.requireNonNull(id, "id")).flatMap(Location::getEmail);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean takesCateringInquiries(UUID id) {
    return locations
        .findById(Objects.requireNonNull(id, "id"))
        .filter(Location::isCateringInquiries)
        .isPresent();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Currency> currency(UUID locationId) {
    return locations
        .findById(Objects.requireNonNull(locationId, "locationId"))
        .map(Location::getCurrency);
  }

  /**
   * Copies what other modules may know of a location into the public record.
   *
   * @param location the stored location
   * @return its profile
   */
  private static LocationProfile profile(Location location) {
    PostalAddress address = location.getAddress();
    return new LocationProfile(
        location.getId(),
        location.getName(),
        new Address(
            address.line1(),
            Objects.requireNonNullElse(address.line2(), ""),
            address.city(),
            address.region(),
            address.postalCode(),
            address.countryCode()),
        location.getPhone(),
        location.getTimeZone(),
        location.getCurrency(),
        location.getSettings().sendOrderEmails());
  }
}

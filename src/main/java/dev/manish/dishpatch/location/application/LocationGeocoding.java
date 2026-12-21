package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Optional;
import java.util.UUID;

/**
 * Puts a location on the map from its address, and gives the staff map its browser key. The Google
 * call runs between two short transactions, never inside one.
 */
public class LocationGeocoding {

  private final LocationManagement locations;
  private final Geocoder geocoder;
  private final MapsProperties properties;

  /**
   * Creates the use cases.
   *
   * @param locations reads the location and saves its point
   * @param geocoder finds where the address is
   * @param properties the browser key
   */
  public LocationGeocoding(
      LocationManagement locations, Geocoder geocoder, MapsProperties properties) {
    this.locations = locations;
    this.geocoder = geocoder;
    this.properties = properties;
  }

  /**
   * Finds where a location's address is and saves the point, which delivery zones measure from.
   *
   * @param id the location id
   * @return the location with its point
   * @throws DomainException with {@code ADDRESS_NOT_FOUND} when Google found no place for the
   *     address, or the geocoder's codes
   */
  public AdminLocation geocode(UUID id) {
    AdminLocation location = locations.get(id);
    Coordinates found =
        geocoder
            .locate(location.address().singleLine())
            .orElseThrow(() ->
                new DomainException(
                    LocationErrorCode.ADDRESS_NOT_FOUND,
                    "Google found no place for the location's address"));
    return locations.placeAt(id, location.address(), found);
  }

  /**
   * The key the staff map loads in the browser. It is restricted by referrer in the Google Cloud
   * console, so it is safe to show, but only staff screens need it.
   *
   * @param id the location the map is for
   * @return the browser key, or empty when none is configured
   */
  public Optional<String> browserKey(UUID id) {
    locations.get(id);
    return Optional.ofNullable(properties.browserKey()).filter(key -> !key.isBlank());
  }
}

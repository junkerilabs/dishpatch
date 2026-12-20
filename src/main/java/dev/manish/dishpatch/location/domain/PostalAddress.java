package dev.manish.dishpatch.location.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Locale;
import java.util.Objects;

/**
 * Where a location is, as written on an envelope. The coordinates come separately, from geocoding.
 *
 * @param line1 street and number
 * @param line2 suite, unit or floor, or null
 * @param city the city or town
 * @param region the state, province or region
 * @param postalCode the ZIP or postal code
 * @param countryCode the ISO 3166-1 alpha-2 country code, stored in upper case
 */
@Embeddable
public record PostalAddress(
    @Column(name = "address_line1", nullable = false) String line1,
    @Column(name = "address_line2") String line2,
    @Column(nullable = false) String city,
    @Column(nullable = false) String region,
    @Column(nullable = false) String postalCode,
    @Column(nullable = false) String countryCode) {

  /** Checks the required parts and stores the country code in upper case. */
  public PostalAddress {
    Objects.requireNonNull(line1, "line1");
    Objects.requireNonNull(city, "city");
    Objects.requireNonNull(region, "region");
    Objects.requireNonNull(postalCode, "postalCode");
    countryCode = Objects.requireNonNull(countryCode, "countryCode").toUpperCase(Locale.ROOT);
  }
}

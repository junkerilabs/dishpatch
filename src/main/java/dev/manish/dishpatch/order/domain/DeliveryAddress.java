package dev.manish.dishpatch.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Locale;
import java.util.Objects;

/**
 * Where a delivery order goes.
 *
 * @param line1 street and number
 * @param line2 suite, unit or floor, or null
 * @param city the city or town
 * @param region the state, province or region
 * @param postalCode the ZIP or postal code
 * @param countryCode the ISO 3166-1 alpha-2 country code, stored in upper case
 * @param instructions drop-off notes for the driver, saved as typed (BR-012), or null
 */
@Embeddable
public record DeliveryAddress(
    @Column(name = "delivery_line1") String line1,
    @Column(name = "delivery_line2") String line2,
    @Column(name = "delivery_city") String city,
    @Column(name = "delivery_region") String region,
    @Column(name = "delivery_postal_code") String postalCode,
    @Column(name = "delivery_country_code") String countryCode,
    @Column(name = "delivery_instructions") String instructions) {

  /** Checks the required parts and stores the country code in upper case. */
  public DeliveryAddress {
    Objects.requireNonNull(line1, "line1");
    Objects.requireNonNull(city, "city");
    Objects.requireNonNull(region, "region");
    Objects.requireNonNull(postalCode, "postalCode");
    countryCode = Objects.requireNonNull(countryCode, "countryCode").toUpperCase(Locale.ROOT);
  }
}

package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.location.LocationProfiles;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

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

  /**
   * An address as it was given.
   *
   * @param address the address
   * @param instructions drop-off notes for the driver, or null
   * @return the same address, as an order keeps it
   */
  public static DeliveryAddress of(
      LocationProfiles.Address address, @Nullable String instructions) {
    return new DeliveryAddress(
        address.line1(),
        address.line2().isEmpty() ? null : address.line2(),
        address.city(),
        address.region(),
        address.postalCode(),
        address.countryCode(),
        instructions);
  }

  /**
   * Whether another address is the same place, whatever the driver is told.
   *
   * @param other the other address
   * @return true for the same place
   */
  public boolean isSamePlace(DeliveryAddress other) {
    return withInstructions(null).equals(other.withInstructions(null));
  }

  private DeliveryAddress withInstructions(@Nullable String other) {
    return new DeliveryAddress(line1, line2, city, region, postalCode, countryCode, other);
  }
}

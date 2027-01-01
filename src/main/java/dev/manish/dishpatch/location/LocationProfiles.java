package dev.manish.dishpatch.location;

import java.time.ZoneId;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only details of the bound tenant's locations for other modules, such as receipt headers and
 * printed times (KAN-141).
 */
public interface LocationProfiles {

  /**
   * A location's details.
   *
   * @param id the location
   * @return the details, or empty when the bound tenant has no such location or it is archived
   */
  Optional<LocationProfile> find(UUID id);

  /**
   * The email address customers write to a location at, which its notices go to as well.
   *
   * @param id the location
   * @return the address, or empty when it has none or {@link #find} finds no such location
   */
  Optional<String> contactEmail(UUID id);

  /**
   * Whether customers may send a location catering inquiries (KAN-300).
   *
   * @param id the location
   * @return true when it turned them on; false when {@link #find} finds no such location
   */
  boolean takesCateringInquiries(UUID id);

  /**
   * What other modules may know of a location.
   *
   * @param id the location
   * @param name the name customers read
   * @param address the street address
   * @param phone the phone number in E.164 form
   * @param timeZone the zone its times are shown in
   * @param currency the currency its prices are in
   * @param sendsOrderEmails whether its customers get emails about their orders, cancellations
   *     included; a receipt that staff send goes out either way
   */
  record LocationProfile(
      UUID id,
      String name,
      Address address,
      String phone,
      ZoneId timeZone,
      Currency currency,
      boolean sendsOrderEmails) {}

  /**
   * A street address.
   *
   * @param line1 street and number
   * @param line2 suite or unit, or empty when there is none
   * @param city the city or town
   * @param region the state or region
   * @param postalCode the ZIP or postal code
   * @param countryCode the ISO 3166-1 alpha-2 country code
   */
  record Address(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode) {

    /** Rejects missing parts; an absent second line is an empty string. */
    public Address {
      Objects.requireNonNull(line1, "line1");
      Objects.requireNonNull(line2, "line2");
      Objects.requireNonNull(city, "city");
      Objects.requireNonNull(region, "region");
      Objects.requireNonNull(postalCode, "postalCode");
      Objects.requireNonNull(countryCode, "countryCode");
    }
  }
}

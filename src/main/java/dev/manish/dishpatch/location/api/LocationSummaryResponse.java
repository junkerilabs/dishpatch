package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.PublicLocation;
import dev.manish.dishpatch.location.application.PublicLocations.LocationWithStatus;
import dev.manish.dishpatch.location.domain.PostalAddress;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A location in the storefront's list.
 *
 * @param id the location id
 * @param slug the URL name
 * @param name the name customers read
 * @param imageUrl the photo's {@code https} address, left out when there is none
 * @param address the street address
 * @param phone the phone number in E.164 form
 * @param coordinates where it is on the map, left out before the address is geocoded
 * @param timeZone the IANA zone its hours are in
 * @param acceptsPickup whether customers may collect orders
 * @param acceptsDelivery whether it delivers
 * @param openNow whether an order placed now is taken
 * @param paused whether staff paused online orders (KAN-497)
 * @param nextOpening when it next takes orders, left out while open or when not within a month
 * @param nextClosing when the doors next close, left out when it does not open within a month, or
 *     does not close within one, as when it is open around the clock
 */
@Schema(name = "LocationSummary")
public record LocationSummaryResponse(
    UUID id,
    String slug,
    String name,
    String imageUrl,
    AddressResponse address,
    @Schema(example = "+12125550123") String phone,
    CoordinatesResponse coordinates,
    @Schema(example = "America/New_York") String timeZone,
    boolean acceptsPickup,
    boolean acceptsDelivery,
    boolean openNow,
    @Schema(
            description =
                "Whether staff paused online orders, whatever the opening hours; nextOpening then"
                    + " says when they start again, and is left out when nobody said when")
        boolean paused,
    Instant nextOpening,
    @Schema(
            description =
                "When the doors next close. Left out when the location does not open within a"
                    + " month, and when it is open and does not close within one, as when it is"
                    + " open around the clock")
        Instant nextClosing) {

  static LocationSummaryResponse of(LocationWithStatus view) {
    PublicLocation location = view.location();
    return new LocationSummaryResponse(
        location.id(),
        location.slug(),
        location.name(),
        location.imageUrl(),
        AddressResponse.of(location.address()),
        location.phone(),
        CoordinatesResponse.of(location),
        location.timeZone().getId(),
        location.rules().acceptsPickup(),
        location.rules().acceptsDelivery(),
        view.openNow(),
        view.paused(),
        view.nextOpening(),
        view.nextClosing());
  }

  /**
   * A street address.
   *
   * @param line1 street and number
   * @param line2 suite or unit, left out when there is none
   * @param city the city or town
   * @param region the state or region
   * @param postalCode the ZIP or postal code
   * @param countryCode the ISO 3166-1 alpha-2 country code
   */
  @Schema(name = "Address")
  public record AddressResponse(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      @Schema(example = "US") String countryCode) {

    static AddressResponse of(PostalAddress address) {
      return new AddressResponse(
          address.line1(),
          address.line2(),
          address.city(),
          address.region(),
          address.postalCode(),
          address.countryCode());
    }
  }

  /**
   * A point on the map in WGS 84, as decimal strings.
   *
   * @param latitude degrees north
   * @param longitude degrees east
   */
  @Schema(name = "Coordinates")
  public record CoordinatesResponse(
      @Schema(type = "string", example = "40.7128") BigDecimal latitude,
      @Schema(type = "string", example = "-74.006") BigDecimal longitude) {

    static CoordinatesResponse of(PublicLocation location) {
      return location.latitude() == null
          ? null
          : new CoordinatesResponse(location.latitude(), location.longitude());
    }
  }
}

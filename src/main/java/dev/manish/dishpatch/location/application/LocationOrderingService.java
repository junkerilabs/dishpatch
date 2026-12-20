package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Answers the ordering modules from the same cached location data and delivery-zone checks the
 * storefront uses, so an order is held to exactly what the storefront showed.
 */
public class LocationOrderingService implements LocationOrdering {

  private final PublicLocationCache locations;
  private final DeliveryZones zones;

  /**
   * Creates the service.
   *
   * @param locations the cached public location data, with hours and closures
   * @param zones the delivery-zone checks
   */
  public LocationOrderingService(PublicLocationCache locations, DeliveryZones zones) {
    this.locations = locations;
    this.zones = zones;
  }

  @Override
  public Optional<OrderingStatus> status(UUID locationId, Instant at) {
    PublicLocation location;
    try {
      location = locations.get(locationId);
    } catch (DomainException e) {
      if (e.code() == PlatformErrorCode.NOT_FOUND) {
        return Optional.empty();
      }
      throw e;
    }
    BusinessHours hours = location.hours();
    return Optional.of(
        new OrderingStatus(
            hours.takesOrdersAt(at),
            hours.nextOpening(at).orElse(null),
            hours.nextClosing(at).orElse(null)));
  }

  @Override
  public PickupCheck checkPickup(UUID locationId) {
    PublicLocation location = locations.get(locationId);
    OrderingRules rules = location.rules();
    BigDecimal minimum =
        rules.pickupMinOrderAmount() != null
            ? rules.pickupMinOrderAmount()
            : rules.minOrderAmount();
    return new PickupCheck(rules.acceptsPickup(), new Money(minimum, location.currency()));
  }

  @Override
  public Charges charges(UUID locationId) {
    PublicLocation location = locations.get(locationId);
    OrderingRules rules = location.rules();
    return new Charges(rules.taxRate(), new Money(rules.serviceFee(), location.currency()));
  }

  @Override
  public DeliveryCheck checkDelivery(UUID locationId, double latitude, double longitude) {
    return answer(zones.quote(locationId, new Coordinates(latitude, longitude)));
  }

  @Override
  public DeliveryCheck checkDelivery(UUID locationId, LocationProfiles.Address address) {
    return answer(
        zones.quote(
            locationId,
            new PostalAddress(
                address.line1(),
                address.line2(),
                address.city(),
                address.region(),
                address.postalCode(),
                address.countryCode())));
  }

  private static DeliveryCheck answer(DeliveryQuote quote) {
    return new DeliveryCheck(
        quote.deliverable(),
        quote.reason() == null ? null : DeliveryRefusal.valueOf(quote.reason().name()),
        quote.zoneId(),
        quote.zoneName(),
        quote.deliveryFee(),
        quote.minOrderAmount());
  }
}

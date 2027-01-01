package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.CateringRules;
import dev.manish.dishpatch.location.domain.CateringTimes;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.ScheduledTimes;
import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers the ordering modules from the same cached location data and delivery-zone checks the
 * storefront uses, so an order is held to exactly what the storefront showed.
 */
public class LocationOrderingService implements LocationOrdering {

  private final PublicLocationCache locations;
  private final DeliveryZones zones;
  private final LocationRepository locationRows;
  private final CateringSchedule catering;
  private final CateringSettingsRepository cateringSettings;
  private final AcceptedPayments acceptedPayments;

  /**
   * Creates the service.
   *
   * @param locations the cached public location data, with hours and closures
   * @param zones the delivery-zone checks
   * @param locationRows the locations themselves, for what the storefront cache leaves out
   * @param catering when and what the locations cater
   * @param cateringSettings the locations' catering settings, for the daily limit
   * @param acceptedPayments how customers may pay a location now
   */
  public LocationOrderingService(
      PublicLocationCache locations,
      DeliveryZones zones,
      LocationRepository locationRows,
      CateringSchedule catering,
      CateringSettingsRepository cateringSettings,
      AcceptedPayments acceptedPayments) {
    this.locations = locations;
    this.zones = zones;
    this.locationRows = locationRows;
    this.catering = catering;
    this.cateringSettings = cateringSettings;
    this.acceptedPayments = acceptedPayments;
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
  public ScheduleCheck checkSchedule(
      UUID locationId, Fulfillment fulfillment, Instant requested, Instant now) {
    PublicLocation location = locations.get(locationId);
    ScheduledTimes times = location.scheduledTimes(fulfillment, now);
    ScheduleRefusal refusal =
        location.acceptingOrders()
            ? times
                .refusal(requested)
                .map(reason -> ScheduleRefusal.valueOf(reason.name()))
                .orElse(null)
            : ScheduleRefusal.ORDERING_PAUSED;
    return new ScheduleCheck(
        refusal,
        times.first().orElse(null),
        times.lastDate(),
        location.rules().preparation(fulfillment));
  }

  @Override
  public Duration deliveryPreparation(UUID locationId) {
    return locations.get(locationId).rules().preparation(Fulfillment.DELIVERY);
  }

  @Override
  public CateringCheck checkCatering(UUID locationId, Instant requested, Instant now) {
    PublicLocation location = locations.get(locationId);
    CateringSchedule.Offer offer = catering.at(location, now);
    CateringRules rules = offer.rules();
    CateringTimes times = offer.times();
    ScheduleRefusal refusal =
        location.acceptingOrders()
            ? times
                .refusal(requested)
                .map(reason -> ScheduleRefusal.valueOf(reason.name()))
                .orElse(null)
            : ScheduleRefusal.ORDERING_PAUSED;
    return new CateringCheck(
        new ScheduleCheck(
            refusal,
            refusal == null ? null : times.first().orElse(null),
            times.lastDate(),
            Duration.ofMinutes(rules.preparationMinutes())),
        times.dateOf(requested),
        new Money(rules.minOrderAmount(), location.currency()),
        rules.maxOrderAmount() == null
            ? null
            : new Money(rules.maxOrderAmount(), location.currency()));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Integer> lockCateringOrdersPerDay(UUID locationId) {
    return cateringSettings
        .findAndLockByLocationId(locationId)
        .map(settings -> settings.getRules().maxOrdersPerDay());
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
  public DeliveryCheck checkDelivery(UUID locationId, double latitude, double longitude) {
    return answer(zones.quote(locationId, new Coordinates(latitude, longitude)));
  }

  @Override
  public DeliveryCheck checkDelivery(UUID locationId, LocationProfiles.Address address) {
    return answer(zones.quote(locationId, postal(address)));
  }

  @Override
  public DeliveryCheck checkDeliveryAnyway(UUID locationId, LocationProfiles.Address address) {
    return answer(zones.quoteAnyway(locationId, postal(address)));
  }

  private static PostalAddress postal(LocationProfiles.Address address) {
    return new PostalAddress(
        address.line1(),
        address.line2(),
        address.city(),
        address.region(),
        address.postalCode(),
        address.countryCode());
  }

  private static DeliveryCheck answer(DeliveryQuote quote) {
    return new DeliveryCheck(
        quote.deliverable(),
        quote.reason() == null ? null : DeliveryRefusal.valueOf(quote.reason().name()),
        quote.zones());
  }

  @Override
  @Transactional(readOnly = true)
  public Charges charges(UUID locationId) {
    // The order prefix is not public, so this reads the location itself, not the storefront cache.
    Location location = saved(locationId);
    OrderingRules rules = location.getOrderingRules();
    LocationSettings.PaymentMethods payments =
        acceptedPayments.now(locationId, location.getSettings()).methods();
    return new Charges(
        rules.taxRate(),
        new Money(rules.restaurantFee(), location.getCurrency()),
        location.getOrderPrefix(),
        payments.online(),
        payments.cashOnPickup(),
        payments.cashOnDelivery(),
        location.isAutoAcceptOrders());
  }

  @Override
  @Transactional(readOnly = true)
  public BigDecimal staffDiscountLimit(UUID locationId) {
    return saved(locationId).getStaffDiscountLimit();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean takingOffNeedsManager(UUID locationId) {
    return saved(locationId).isTakingOffNeedsManager();
  }

  private Location saved(UUID locationId) {
    return locationRows
        .findById(locationId)
        .orElseThrow(() ->
            new DomainException(
                PlatformErrorCode.NOT_FOUND, "No location %s".formatted(locationId)));
  }
}

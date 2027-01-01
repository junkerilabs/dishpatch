package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationOrdering.ZoneTerms;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.DeliveryZoneMatches;
import dev.manish.dishpatch.location.infrastructure.DeliveryZoneRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Delivery zones: staff draw them, and the storefront asks whether a place is in one and what
 * delivery there costs (KAN-79). Every staff change is written to the audit log.
 */
public class DeliveryZones {

  private static final String TARGET = "delivery_zone";
  private static final String NAME_CONSTRAINT = "uq_delivery_zones_location_id_name";

  private final DeliveryZoneRepository zones;
  private final DeliveryZoneMatches matches;
  private final LocationRepository locations;
  private final Geocoder geocoder;
  private final ApplicationEventPublisher events;
  private final TransactionOperations readOnly;

  /**
   * Creates the use cases.
   *
   * @param zones the zone table
   * @param matches finds the zones that cover a point
   * @param locations the location table
   * @param geocoder finds where an address is
   * @param events publishes audit events
   * @param readOnly runs the zone lookup of an address check in a read-only transaction once the
   *     address is geocoded, so no connection is held during the Google call
   */
  public DeliveryZones(
      DeliveryZoneRepository zones,
      DeliveryZoneMatches matches,
      LocationRepository locations,
      Geocoder geocoder,
      ApplicationEventPublisher events,
      TransactionOperations readOnly) {
    this.zones = zones;
    this.matches = matches;
    this.locations = locations;
    this.geocoder = geocoder;
    this.events = events;
    this.readOnly = readOnly;
  }

  /**
   * A location's zones by name.
   *
   * @param locationId the location
   * @return the zones
   * @throws DomainException with {@code NOT_FOUND} when there is no such location
   */
  @Transactional(readOnly = true)
  public List<DeliveryZone> list(UUID locationId) {
    location(locationId);
    return zones.findByLocationIdOrderByName(locationId);
  }

  /**
   * Adds a zone to a location. The location's row is locked before the count, so two adds at once
   * cannot both pass the limit.
   *
   * @param locationId the location
   * @param shape where it delivers
   * @param terms its name, fee and minimum order
   * @return the new zone
   * @throws DomainException with {@code DELIVERY_ZONE_NAME_TAKEN} when the name is used, or {@code
   *     DELIVERY_ZONE_LIMIT_REACHED} when the location has the most zones it may
   */
  @Transactional
  public DeliveryZone create(UUID locationId, DeliveryZone.Shape shape, DeliveryZone.Terms terms) {
    if (locations.findLockedById(locationId).isEmpty()) {
      throw noLocation(locationId);
    }
    if (zones.countByLocationId(locationId) >= DeliveryZone.MAX_PER_LOCATION) {
      throw new DomainException(
          LocationErrorCode.DELIVERY_ZONE_LIMIT_REACHED,
          "A location may have %d delivery zones".formatted(DeliveryZone.MAX_PER_LOCATION));
    }
    DeliveryZone saved = save(new DeliveryZone(locationId, shape, terms));
    audit("DELIVERY_ZONE_CREATED", saved.getId());
    return saved;
  }

  /**
   * Replaces a zone's shape and terms.
   *
   * @param locationId the location
   * @param zoneId the zone
   * @param precondition the version the caller read
   * @param shape where it delivers
   * @param terms its name, fee and minimum order
   * @return the zone after the change
   */
  @Transactional
  public DeliveryZone update(
      UUID locationId,
      UUID zoneId,
      IfMatch precondition,
      DeliveryZone.Shape shape,
      DeliveryZone.Terms terms) {
    DeliveryZone zone = zone(locationId, zoneId);
    precondition.check(zone.getVersion());
    zone.change(shape, terms);
    DeliveryZone saved = save(zone);
    audit("DELIVERY_ZONE_UPDATED", zoneId);
    return saved;
  }

  /**
   * Removes a zone.
   *
   * @param locationId the location
   * @param zoneId the zone
   */
  @Transactional
  public void delete(UUID locationId, UUID zoneId) {
    zones.delete(zone(locationId, zoneId));
    audit("DELIVERY_ZONE_DELETED", zoneId);
  }

  /**
   * Whether a location delivers to a point, and the fee and minimum order there.
   *
   * @param locationId the location
   * @param point where the customer is
   * @return the answer
   */
  @Transactional(readOnly = true)
  public DeliveryQuote quote(UUID locationId, Coordinates point) {
    return quoteAt(locationId, point);
  }

  /**
   * Whether a location delivers to an address, for checkout: neither the restaurant's nor the
   * platform's lookup budget refuses it. The address is geocoded once and the answer stored, so
   * repeat checks make no Google call.
   *
   * @param locationId the location
   * @param address where the customer is
   * @return the answer
   * @throws DomainException with {@code ADDRESS_NOT_FOUND} when Google found no place for it, or
   *     the geocoder's codes
   */
  public DeliveryQuote quote(UUID locationId, PostalAddress address) {
    return quoteAddress(locationId, address, false);
  }

  /**
   * Whether a location delivers to an address, for the public delivery check: a Google lookup
   * spends from the restaurant's and the platform's daily budgets (KAN-266).
   *
   * @param locationId the location
   * @param address where the customer is
   * @return the answer
   * @throws DomainException with {@code ADDRESS_NOT_FOUND} when Google found no place for it,
   *     {@code MAPS_BUDGET_EXHAUSTED} when today's budget is spent, or the geocoder's codes
   */
  public DeliveryQuote quoteWithinBudget(UUID locationId, PostalAddress address) {
    return quoteAddress(locationId, address, true);
  }

  /**
   * What a delivery that staff make anyway costs (KAN-488): as {@link #quote(UUID, PostalAddress)}
   * says for an address in a zone, and the location's own fee and minimum order for any other, also
   * when the address can't be looked up.
   *
   * @param locationId the location
   * @param address where the customer is
   * @return the answer, which refuses only where the location delivers nothing
   */
  public DeliveryQuote quoteAnyway(UUID locationId, PostalAddress address) {
    DeliveryQuote quote;
    try {
      quote = quoteAddress(locationId, address, false);
    } catch (DomainException unknown) {
      if (unknown.code() == PlatformErrorCode.NOT_FOUND) {
        throw unknown;
      }
      quote = DeliveryQuote.refused(DeliveryQuote.Reason.OUTSIDE_DELIVERY_ZONES);
    }
    return quote.reason() == DeliveryQuote.Reason.OUTSIDE_DELIVERY_ZONES
        ? readOnly.execute(status -> standard(location(locationId)))
        : quote;
  }

  private static DeliveryQuote standard(Location location) {
    OrderingRules rules = location.getOrderingRules();
    return new DeliveryQuote(
        true,
        null,
        List.of(
            new ZoneTerms(
                null,
                null,
                new Money(rules.deliveryFee(), location.getCurrency()),
                new Money(minimum(rules), location.getCurrency()))));
  }

  private DeliveryQuote quoteAddress(UUID locationId, PostalAddress address, boolean budgeted) {
    // Validate the location before geocoding (KAN-266): an unknown location, or one that does
    // not deliver, must not spend Google quota or store the caller's address.
    Boolean delivers =
        readOnly.execute(status -> location(locationId).getOrderingRules().acceptsDelivery());
    if (!Boolean.TRUE.equals(delivers)) {
      return DeliveryQuote.refused(DeliveryQuote.Reason.DELIVERY_NOT_OFFERED);
    }
    String line = address.singleLine();
    Coordinates point =
        (budgeted ? geocoder.locateWithinBudget(line) : geocoder.locate(line))
            .orElseThrow(() ->
                new DomainException(
                    LocationErrorCode.ADDRESS_NOT_FOUND, "Google found no place for the address"));
    return readOnly.execute(status -> quoteAt(locationId, point));
  }

  private DeliveryQuote quoteAt(UUID locationId, Coordinates point) {
    Location location = location(locationId);
    OrderingRules rules = location.getOrderingRules();
    if (!rules.acceptsDelivery()) {
      return DeliveryQuote.refused(DeliveryQuote.Reason.DELIVERY_NOT_OFFERED);
    }
    List<UUID> covering = matches.covering(locationId, point);
    if (covering.isEmpty()) {
      return DeliveryQuote.refused(DeliveryQuote.Reason.OUTSIDE_DELIVERY_ZONES);
    }
    Map<UUID, DeliveryZone> byId =
        zones.findByIdIn(covering).stream()
            .collect(Collectors.toMap(DeliveryZone::getId, Function.identity()));
    return new DeliveryQuote(
        true,
        null,
        covering.stream().map(byId::get).map(zone -> terms(zone, location, rules)).toList());
  }

  private static ZoneTerms terms(DeliveryZone zone, Location location, OrderingRules rules) {
    BigDecimal fee = zone.getDeliveryFee().orElse(rules.deliveryFee());
    BigDecimal minimum = zone.getMinOrderAmount().orElseGet(() -> minimum(rules));
    return new ZoneTerms(
        zone.getId(),
        zone.getName(),
        new Money(fee, location.getCurrency()),
        new Money(minimum, location.getCurrency()));
  }

  private static BigDecimal minimum(OrderingRules rules) {
    return Objects.requireNonNullElse(rules.deliveryMinOrderAmount(), rules.minOrderAmount());
  }

  private Location location(UUID id) {
    return locations.findById(id).orElseThrow(() -> noLocation(id));
  }

  private static DomainException noLocation(UUID id) {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id));
  }

  private DeliveryZone zone(UUID locationId, UUID zoneId) {
    return zones
        .findByIdAndLocationId(zoneId, locationId)
        .orElseThrow(() ->
            new DomainException(
                PlatformErrorCode.NOT_FOUND, "No delivery zone %s".formatted(zoneId)));
  }

  private DeliveryZone save(DeliveryZone zone) {
    return UniqueConstraints.save(
        () -> zones.saveAndFlush(zone),
        NAME_CONSTRAINT,
        () ->
            new DomainException(
                LocationErrorCode.DELIVERY_ZONE_NAME_TAKEN,
                "Another zone is already called %s".formatted(zone.getName())));
  }

  private void audit(String action, UUID id) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, TARGET, id.toString()));
  }
}

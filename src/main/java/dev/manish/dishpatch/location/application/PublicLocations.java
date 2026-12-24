package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.CateringTimes;
import dev.manish.dishpatch.location.domain.ScheduledTimes;
import dev.manish.dishpatch.pricing.Fulfillment;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * The storefront's location reads: the cached copy of each location with whether it takes orders
 * now, which is worked out from the copy on every request.
 */
public class PublicLocations {

  private final PublicLocationCache cache;
  private final CateringSchedule catering;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param cache the cached copies
   * @param catering when the locations cater
   * @param clock the source of the current time
   */
  public PublicLocations(PublicLocationCache cache, CateringSchedule catering, Clock clock) {
    this.cache = cache;
    this.catering = catering;
    this.clock = clock;
  }

  /**
   * One location of the bound tenant with its status now.
   *
   * @param id the location id
   * @return the location and status
   */
  public LocationWithStatus get(UUID id) {
    return withStatus(cache.get(id), clock.instant());
  }

  /**
   * A page of the bound tenant's locations with their status now.
   *
   * @param pageable the page, already checked against the sort allow-list
   * @return the page
   */
  public Page<LocationWithStatus> list(Pageable pageable) {
    Instant now = clock.instant();
    return cache.list(pageable).map(location -> withStatus(location, now));
  }

  /**
   * The later times a guest can order for on one date (KAN-298), the same ones checkout accepts.
   *
   * @param id the location id
   * @param fulfillment pickup or delivery
   * @param date the date in the location's time zone, or null for the first one with a time
   * @return the times; none when the location takes no scheduled orders or not that fulfillment
   */
  public OrderTimes orderTimes(UUID id, Fulfillment fulfillment, LocalDate date) {
    PublicLocation location = cache.get(id);
    Instant now = clock.instant();
    ScheduledTimes times = location.scheduledTimes(fulfillment, now);
    LocalDate shown =
        date != null ? date : times.first().map(times::dateOf).orElseGet(() -> times.dateOf(now));
    return new OrderTimes(
        location.timeZone(),
        shown,
        times.lastDate(),
        location.rules().offers(fulfillment) ? times.on(shown) : List.of());
  }

  /**
   * The times a guest can order catering for on one date (KAN-304), the same ones checkout accepts.
   * A date that already has as many orders as the location takes still lists its times.
   *
   * @param id the location id
   * @param fulfillment pickup or delivery
   * @param date the date in the location's time zone, or null for the first one with a time
   * @return the times; none when the location takes no catering orders or not that fulfillment
   */
  public OrderTimes cateringTimes(UUID id, Fulfillment fulfillment, LocalDate date) {
    PublicLocation location = cache.get(id);
    Instant now = clock.instant();
    CateringTimes times = catering.at(location, now).times();
    LocalDate shown =
        date != null ? date : times.first().map(times::dateOf).orElseGet(() -> times.dateOf(now));
    boolean offered = location.acceptingOrders() && location.rules().offers(fulfillment);
    return new OrderTimes(
        location.timeZone(), shown, times.lastDate(), offered ? times.on(shown) : List.of());
  }

  /**
   * The times a guest can order for on one date.
   *
   * @param timeZone the location's time zone
   * @param date the date
   * @param lastDate the last date that can be asked for
   * @param times the times, in order
   */
  public record OrderTimes(
      ZoneId timeZone, LocalDate date, LocalDate lastDate, List<Instant> times) {

    /** Copies the times. */
    public OrderTimes {
      times = List.copyOf(times);
    }
  }

  private static LocationWithStatus withStatus(PublicLocation location, Instant now) {
    BusinessHours hours = location.hours();
    return new LocationWithStatus(
        location,
        now.atZone(location.timeZone()).toLocalDate(),
        hours.takesOrdersAt(now),
        hours.nextOpening(now).orElse(null),
        hours.nextClosing(now).orElse(null));
  }

  /**
   * A location with whether it takes orders at the time asked.
   *
   * @param location the location
   * @param today the location's date at the time asked
   * @param openNow whether an order placed now is taken
   * @param nextOpening when it next starts taking orders, or null when open now or not soon
   * @param nextClosing when the doors next close, or null when it does not open soon
   */
  public record LocationWithStatus(
      PublicLocation location,
      LocalDate today,
      boolean openNow,
      Instant nextOpening,
      Instant nextClosing) {}
}

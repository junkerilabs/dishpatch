package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.BusinessHours;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * The storefront's location reads: the cached copy of each location with whether it takes orders
 * now, which is worked out from the copy on every request.
 */
public class PublicLocations {

  private final PublicLocationCache cache;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param cache the cached copies
   * @param clock the source of the current time
   */
  public PublicLocations(PublicLocationCache cache, Clock clock) {
    this.cache = cache;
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

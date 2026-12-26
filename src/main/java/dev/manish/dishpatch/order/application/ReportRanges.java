package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Works out which days and locations a sales report covers. Managers get only their locations
 * (BR-007); owners get every location that had orders.
 */
@Component
class ReportRanges {

  /** The longest range one report covers. */
  static final int MAX_DAYS = 366;

  /** How many days a report covers when the caller gives no start. */
  static final int DEFAULT_DAYS = 30;

  private static final int DAYS_IN_WEEK = 7;

  /** The zone for a location whose own zone is unknown, such as an archived one (BR-008). */
  static final ZoneId DEFAULT_ZONE = ZoneId.of("America/New_York");

  /** The zone whose local day starts first, so its today is never behind a location's. */
  private static final ZoneId LATEST_ZONE = ZoneOffset.ofHours(14);

  private final OrderAnalyticsQueries queries;
  private final LocationProfiles locations;
  private final Clock clock;

  /**
   * Creates the helper.
   *
   * @param queries finds the locations that had orders
   * @param locations reads each location's time zone
   * @param clock decides today, when the caller gives no last day
   */
  ReportRanges(OrderAnalyticsQueries queries, LocationProfiles locations, Clock clock) {
    this.queries = queries;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * The days and locations of a report.
   *
   * @param staff the signed-in owner or manager
   * @param firstDay the first day, or empty for {@value #DEFAULT_DAYS} days up to the last
   * @param lastDay the last day, or empty for the latest today among the locations reported
   * @param locationId only this location, or empty for all the caller's locations
   * @param withPeriodBefore whether an owner's locations that only had orders in the period before
   *     count too
   * @return the range, with each location's zone
   * @throws DomainException with {@link OrderErrorCode#REPORT_RANGE_INVALID} for a range that ends
   *     before it starts or is longer than {@value #MAX_DAYS} days, or with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when a
   *     manager names a location they do not manage
   */
  ReportRange resolve(
      StaffMember staff,
      Optional<LocalDate> firstDay,
      Optional<LocalDate> lastDay,
      Optional<UUID> locationId,
      boolean withPeriodBefore) {
    if (firstDay.isPresent() && lastDay.isPresent()) {
      checkRange(firstDay.get(), lastDay.get());
    }
    locationId.ifPresent(staff::requireWorksAt);
    // No local today is later than the one at UTC+14, so this window holds every location's.
    LocalDate latest = lastDay.orElseGet(() -> LocalDate.now(clock.withZone(LATEST_ZONE)));
    LocalDate first = firstDay.orElse(latest.minusDays(DEFAULT_DAYS));
    LocalDate earliest = withPeriodBefore ? first.minusDays(daysBack(first, latest)) : first;
    Map<UUID, ZoneId> zones = new LinkedHashMap<>();
    for (UUID location : locationsFor(staff, earliest, latest, locationId)) {
      zones.put(location, zoneOf(location));
    }
    LocalDate to = lastDay.orElseGet(() -> latestToday(zones.values()));
    LocalDate from = firstDay.orElse(to.minusDays(DEFAULT_DAYS - 1L));
    checkRange(from, to);
    return new ReportRange(from, to, zones);
  }

  /**
   * The zone a location's days are cut in.
   *
   * @param location the location
   * @return its own zone, or {@link #DEFAULT_ZONE} when it is archived
   */
  ZoneId zoneOf(UUID location) {
    return locations.find(location).map(LocationProfile::timeZone).orElse(DEFAULT_ZONE);
  }

  /**
   * How far back the period starts that a range is compared with: as many days as the range has, so
   * that it ends just before it, or a week for a single day, so that it is the same weekday.
   *
   * @param from the first day
   * @param to the last day
   * @return the days
   */
  static long daysBack(LocalDate from, LocalDate to) {
    return from.equals(to) ? DAYS_IN_WEEK : ChronoUnit.DAYS.between(from, to) + 1;
  }

  /**
   * Every location whose orders the caller may see.
   *
   * @param staff the signed-in owner or manager
   * @return a manager's locations, or all that ever had an order for an owner
   */
  Collection<UUID> everyLocationOf(StaffMember staff) {
    return staff.everyLocation()
        ? queries.locationsWithOrders(Instant.EPOCH, clock.instant())
        : staff.locationIds();
  }

  /**
   * The latest of the locations' own todays, so a default range ends on the newest local day any of
   * them has reached; New York's today when there are none.
   */
  private LocalDate latestToday(Collection<ZoneId> zones) {
    return zones.stream()
        .map(zone -> LocalDate.now(clock.withZone(zone)))
        .max(Comparator.naturalOrder())
        .orElseGet(() -> LocalDate.now(clock.withZone(DEFAULT_ZONE)));
  }

  private static void checkRange(LocalDate from, LocalDate to) {
    if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
      throw new DomainException(
          OrderErrorCode.REPORT_RANGE_INVALID,
          "The range must end on or after its start and cover at most %d days".formatted(MAX_DAYS));
    }
  }

  private Collection<UUID> locationsFor(
      StaffMember staff, LocalDate from, LocalDate to, Optional<UUID> locationId) {
    if (locationId.isPresent()) {
      return List.of(locationId.get());
    }
    if (!staff.everyLocation()) {
      return staff.locationIds();
    }
    // Wide enough for any zone; each location's own query keeps only its local days.
    Instant start = from.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    Instant end = to.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant();
    return queries.locationsWithOrders(start, end);
  }

  /**
   * The days and locations of a report.
   *
   * @param from the first day
   * @param to the last day
   * @param zones each location's time zone
   */
  record ReportRange(LocalDate from, LocalDate to, Map<UUID, ZoneId> zones) {}
}

package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries.DayRow;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Order counts and sales per day for owners and managers (KAN-212), each location's days in its own
 * time zone. Managers see only their locations (BR-007); owners see every location that had orders.
 */
@Service
public class OrderAnalytics {

  /** The longest range one report covers. */
  static final int MAX_DAYS = 366;

  /** How many days a report covers when the caller gives no start. */
  static final int DEFAULT_DAYS = 30;

  /** The zone for a location whose own zone is unknown, such as an archived one (BR-008). */
  static final ZoneId DEFAULT_ZONE = ZoneId.of("America/New_York");

  /** The zone whose local day starts first, so its today is never behind a location's. */
  private static final ZoneId LATEST_ZONE = ZoneOffset.ofHours(14);

  private final OrderAnalyticsQueries queries;
  private final LocationProfiles locations;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param queries sums the orders
   * @param locations reads each location's time zone
   * @param clock decides today, when the caller gives no last day
   */
  OrderAnalytics(OrderAnalyticsQueries queries, LocationProfiles locations, Clock clock) {
    this.queries = queries;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * The days of a range at the locations the caller may see.
   *
   * @param staff the signed-in owner or manager
   * @param firstDay the first day, or empty for {@value #DEFAULT_DAYS} days up to the last
   * @param lastDay the last day, or empty for the latest today among the locations reported
   * @param locationId only this location, or empty for all the caller's locations
   * @return a row per location, day and fulfillment that had orders, by day then location
   * @throws DomainException with {@link OrderErrorCode#REPORT_RANGE_INVALID} for a range that ends
   *     before it starts or is longer than {@value #MAX_DAYS} days, or with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when a
   *     manager names a location they do not manage
   */
  @Transactional(readOnly = true)
  public List<LocationDay> daily(
      StaffMember staff,
      Optional<LocalDate> firstDay,
      Optional<LocalDate> lastDay,
      Optional<UUID> locationId) {
    if (firstDay.isPresent() && lastDay.isPresent()) {
      checkRange(firstDay.get(), lastDay.get());
    }
    locationId.ifPresent(staff::requireWorksAt);
    // No local today is later than the one at UTC+14, so this window holds every location's.
    LocalDate latest = lastDay.orElseGet(() -> LocalDate.now(clock.withZone(LATEST_ZONE)));
    Map<UUID, ZoneId> zones = new LinkedHashMap<>();
    for (UUID location :
        locationsFor(staff, firstDay.orElse(latest.minusDays(DEFAULT_DAYS)), latest, locationId)) {
      zones.put(
          location, locations.find(location).map(LocationProfile::timeZone).orElse(DEFAULT_ZONE));
    }
    LocalDate to = lastDay.orElseGet(() -> latestToday(zones.values()));
    LocalDate from = firstDay.orElse(to.minusDays(DEFAULT_DAYS - 1L));
    checkRange(from, to);
    List<LocationDay> days = new ArrayList<>();
    for (Map.Entry<UUID, ZoneId> entry : zones.entrySet()) {
      UUID location = entry.getKey();
      ZoneId zone = entry.getValue();
      for (DayRow row : queries.daily(location, zone, from, to)) {
        days.add(
            new LocationDay(
                location,
                row.day(),
                row.fulfillment(),
                row.currency(),
                row.orders(),
                row.sales(),
                row.cancelledOrders(),
                row.cancelledAmount(),
                row.refunded(),
                row.cateringOrders(),
                row.cateringSales()));
      }
    }
    days.sort(
        Comparator.comparing(LocationDay::day)
            .thenComparing(day -> day.locationId().toString())
            .thenComparing(LocationDay::fulfillment));
    return days;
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
   * One location's orders of one fulfillment on one local day.
   *
   * @param locationId the location
   * @param day the day in the location's zone
   * @param fulfillment pickup or delivery
   * @param currency the orders' currency code
   * @param orders orders that count as sales: not cancelled, and paid if paid by card
   * @param sales what those orders came to
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on the day's orders
   * @param cateringOrders how many of {@code orders} were for catering (KAN-304)
   * @param cateringSales how much of {@code sales} was catering
   */
  public record LocationDay(
      UUID locationId,
      LocalDate day,
      Fulfillment fulfillment,
      String currency,
      int orders,
      BigDecimal sales,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      int cateringOrders,
      BigDecimal cateringSales) {}
}

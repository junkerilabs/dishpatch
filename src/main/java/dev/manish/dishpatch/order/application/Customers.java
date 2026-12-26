package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.loyalty.LoyaltyMembers;
import dev.manish.dishpatch.loyalty.LoyaltyMembers.Standing;
import dev.manish.dishpatch.order.domain.OrderingCustomer;
import dev.manish.dishpatch.order.domain.OrderingCustomer.Favorite;
import dev.manish.dishpatch.order.domain.OrderingCustomer.LastAddress;
import dev.manish.dishpatch.order.domain.OrderingCustomer.RecentOrder;
import dev.manish.dishpatch.order.domain.OrderingCustomer.SegmentCounts;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.BusiestLocation;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.CustomerSearch;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.Scope;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.ReportTransaction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The people who order at a restaurant (KAN-318), with and without an account, worked out from
 * their orders. Managers get only those who ordered at their locations, and only those orders
 * (BR-007); owners get everyone.
 */
@Service
public class Customers {

  /** The most customers an export holds, as the loyalty exports allow. */
  public static final int EXPORT_ROWS = 50_000;

  /** Orders in the last six months that make a regular, Square's default. */
  static final int REGULAR_ORDERS = 3;

  private static final int REGULAR_MONTHS = 6;
  private static final Duration NOT_SEEN = Duration.ofDays(60);
  private static final int FAVORITES = 5;
  private static final int RECENT_ORDERS = 10;
  private static final int EXPORT_BATCH = 500;

  /** Fewer digits than this in a search are not looked for in phone numbers. */
  private static final int MIN_PHONE_DIGITS = 3;

  /** The digits of a phone number without its country code; no fewer count as a whole number. */
  private static final int WHOLE_PHONE_DIGITS = 10;

  private final CustomerQueries queries;
  private final ReportRanges ranges;
  private final LocationProfiles locations;
  private final LoyaltyMembers loyalty;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param queries reads customers from the orders
   * @param ranges knows whose orders the caller may see
   * @param locations reads a location's time zone
   * @param loyalty reads customers' points and tiers
   * @param events records exports in the audit log
   * @param clock decides which month it is
   */
  Customers(
      CustomerQueries queries,
      ReportRanges ranges,
      LocationProfiles locations,
      LoyaltyMembers loyalty,
      ApplicationEventPublisher events,
      Clock clock) {
    this.queries = queries;
    this.ranges = ranges;
    this.locations = locations;
    this.loyalty = loyalty;
    this.events = events;
    this.clock = clock;
  }

  /**
   * One page of customers, with how many each segment has.
   *
   * @param staff the signed-in owner or manager
   * @param filter which customers, and in what order
   * @param page the page, from 0
   * @param size the most customers on it
   * @return the page
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when a
   *     manager names a location they do not manage
   */
  @Transactional(readOnly = true)
  public CustomerPage page(StaffMember staff, CustomerFilter filter, int page, int size) {
    return search(staff, filter)
        .map(search ->
            new CustomerPage(
                Optional.of(search.scope().currency()),
                withStandings(queries.page(search, (long) page * size, size)),
                queries.counts(search)))
        .orElseGet(() -> new CustomerPage(Optional.empty(), List.of(), SegmentCounts.NONE));
  }

  /**
   * One customer: their figures, what they order most and their latest orders.
   *
   * @param staff the signed-in owner or manager
   * @param customerId the id from the list
   * @return the customer
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when no customer at the
   *     caller's locations has that id
   */
  @Transactional(readOnly = true)
  public CustomerDetail get(StaffMember staff, UUID customerId) {
    Collection<UUID> locationIds = locationsOf(staff, Optional.empty());
    return busiest(locationIds)
        .flatMap(busiest ->
            queries
                .emailOf(customerId, locationIds)
                .flatMap(email ->
                    queries.one(
                        email, new Scope(locationIds, busiest.currency()), regularSince(now())))
                .map(row -> detail(row, locationIds, busiest.currency())))
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "There is no such customer."));
  }

  /**
   * Checks an export and records it in the audit log, before any row is written.
   *
   * @param staff the signed-in owner
   * @param filter which customers
   * @throws DomainException as {@link #page} does
   */
  @Transactional
  public void beginExport(StaffMember staff, CustomerFilter filter) {
    filter.locationId().ifPresent(staff::requireWorksAt);
    events.publishEvent(
        new AuditEvent(
            "CUSTOMERS_EXPORTED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            filter.locationId().map(id -> "location").orElse(null),
            filter.locationId().map(UUID::toString).orElse(null)));
  }

  /**
   * Hands the customers of an export to a consumer, at most {@value #EXPORT_ROWS}.
   *
   * @param staff the signed-in owner
   * @param filter which customers, and in what order
   * @param rows takes each customer
   */
  @ReportTransaction
  public void each(StaffMember staff, CustomerFilter filter, Consumer<Customer> rows) {
    search(staff, filter)
        .ifPresent(search -> {
          List<OrderingCustomer> batch = new ArrayList<>(EXPORT_BATCH);
          queries.each(
              search,
              EXPORT_ROWS,
              row -> {
                batch.add(row);
                if (batch.size() == EXPORT_BATCH) {
                  withStandings(batch).forEach(rows);
                  batch.clear();
                }
              });
          withStandings(batch).forEach(rows);
        });
  }

  private CustomerDetail detail(
      OrderingCustomer row, Collection<UUID> locationIds, String currency) {
    return new CustomerDetail(
        withStandings(List.of(row)).getFirst(),
        currency,
        row.ordersInCurrency() == 0
            ? BigDecimal.ZERO
            : row.spent()
                .divide(BigDecimal.valueOf(row.ordersInCurrency()), 2, RoundingMode.HALF_UP),
        queries.lastAddress(row.email(), locationIds),
        queries.favorites(row.email(), locationIds, FAVORITES),
        queries.recent(row.email(), locationIds, RECENT_ORDERS));
  }

  private List<Customer> withStandings(List<OrderingCustomer> rows) {
    Map<UUID, Standing> standings =
        loyalty.standings(
            rows.stream().map(OrderingCustomer::userId).flatMap(Optional::stream).toList());
    return rows.stream().map(row -> new Customer(row, row.userId().map(standings::get))).toList();
  }

  private Optional<CustomerSearch> search(StaffMember staff, CustomerFilter filter) {
    Collection<UUID> locationIds = locationsOf(staff, filter.locationId());
    return busiest(locationIds)
        .map(busiest -> {
          ZonedDateTime now = now().withZoneSameInstant(zoneOf(busiest.locationId()));
          String text = filter.search().orElse("").strip().toLowerCase(Locale.ROOT);
          final boolean anyPart = staff.everyLocation() || text.isEmpty();
          String digits = text.replaceAll("\\D", "");
          return new CustomerSearch(
              new Scope(locationIds, busiest.currency()),
              filter.segment().name(),
              containing(text),
              // Managers see emails and phone numbers masked, so only whole ones match for them:
              // repeated searches for a part would spell out what the mask hides (KAN-276).
              anyPart ? containing(text) : escaped(text),
              phonePattern(digits, anyPart),
              now.withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS).toInstant(),
              regularSince(now),
              REGULAR_ORDERS,
              now.toInstant().minus(NOT_SEEN),
              filter.sort().name());
        });
  }

  private Optional<BusiestLocation> busiest(Collection<UUID> locationIds) {
    return locationIds.isEmpty() ? Optional.empty() : queries.busiest(locationIds);
  }

  private Collection<UUID> locationsOf(StaffMember staff, Optional<UUID> locationId) {
    if (locationId.isPresent()) {
      staff.requireWorksAt(locationId.get());
      return List.of(locationId.get());
    }
    return ranges.everyLocationOf(staff);
  }

  private ZoneId zoneOf(UUID locationId) {
    return locations.find(locationId).map(LocationProfile::timeZone).orElse(clock.getZone());
  }

  private ZonedDateTime now() {
    return ZonedDateTime.now(clock);
  }

  private static Instant regularSince(ZonedDateTime now) {
    return now.minusMonths(REGULAR_MONTHS).toInstant();
  }

  private static String phonePattern(String digits, boolean anyPart) {
    if (anyPart) {
      return digits.length() < MIN_PHONE_DIGITS ? "" : containing(digits);
    }
    // The end of the number, so that it is found without its country code.
    return digits.length() < WHOLE_PHONE_DIGITS ? "" : "%%%s".formatted(digits);
  }

  /** A {@code LIKE} pattern that finds the text anywhere, with its wildcards as themselves. */
  private static String containing(String text) {
    return "%%%s%%".formatted(escaped(text));
  }

  private static String escaped(String text) {
    return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  /** Which customers to list. */
  public enum Segment {
    /** Everyone. */
    ALL,
    /** Those whose first order was this calendar month. */
    NEW_THIS_MONTH,
    /** Those with at least three orders in the last six months. */
    REGULARS,
    /** Those whose last order was more than 60 days ago. */
    NOT_SEEN_LATELY,
    /** Those in the rewards program now. */
    MEMBERS
  }

  /** The order of a list of customers. */
  public enum CustomerSort {
    /** Latest order first. */
    LAST_ORDER,
    /** Highest spend first. */
    SPENT,
    /** Most orders first. */
    ORDERS
  }

  /**
   * Which customers to list, and how.
   *
   * @param segment the kind of customer
   * @param search part of a name, email or phone number, or empty for everyone
   * @param locationId only orders at this location, or empty for all the caller's locations
   * @param sort the order
   */
  public record CustomerFilter(
      Segment segment, Optional<String> search, Optional<UUID> locationId, CustomerSort sort) {}

  /**
   * One page of customers.
   *
   * @param currency the currency of what they spent, or empty when there are no orders yet
   * @param customers the customers
   * @param counts how many each segment has among those the search finds
   */
  public record CustomerPage(
      Optional<String> currency, List<Customer> customers, SegmentCounts counts) {}

  /**
   * A customer.
   *
   * @param row who they are and what their orders come to
   * @param standing their points and tier, or empty when they are not in the loyalty program
   */
  public record Customer(OrderingCustomer row, Optional<Standing> standing) {}

  /**
   * One customer in full.
   *
   * @param customer the customer
   * @param currency the currency of what they spent
   * @param averageOrder what they spent for each order
   * @param lastAddress where their latest delivery went
   * @param favorites what they order most
   * @param recentOrders their latest orders
   */
  public record CustomerDetail(
      Customer customer,
      String currency,
      BigDecimal averageOrder,
      Optional<LastAddress> lastAddress,
      List<Favorite> favorites,
      List<RecentOrder> recentOrders) {}
}

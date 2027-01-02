package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.loyalty.LoyaltyMembers;
import dev.manish.dishpatch.loyalty.LoyaltyMembers.Standing;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderingCustomer;
import dev.manish.dishpatch.order.domain.OrderingCustomer.Favorite;
import dev.manish.dishpatch.order.domain.OrderingCustomer.LastAddress;
import dev.manish.dishpatch.order.domain.OrderingCustomer.RecentOrder;
import dev.manish.dishpatch.order.domain.OrderingCustomer.SegmentCounts;
import dev.manish.dishpatch.order.domain.TillCustomer;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.BusiestLocation;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.CustomerSearch;
import dev.manish.dishpatch.order.infrastructure.CustomerQueries.Scope;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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

  /** Orders a till offers again; who asks for more is asking for their usual. */
  private static final int TILL_ORDERS = 5;

  /** A {@code LIKE} pattern that no name matches. */
  private static final String NOBODY = "";

  private final CustomerQueries queries;
  private final OrderRepository orders;
  private final ReportRanges ranges;
  private final LocationProfiles locations;
  private final LoyaltyMembers loyalty;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param queries reads customers from the orders
   * @param orders reads the orders a customer had
   * @param ranges knows whose orders the caller may see
   * @param locations reads a location's time zone
   * @param loyalty reads customers' points and tiers
   * @param events records exports in the audit log
   * @param clock decides which month it is
   */
  Customers(
      CustomerQueries queries,
      OrderRepository orders,
      ReportRanges ranges,
      LocationProfiles locations,
      LoyaltyMembers loyalty,
      ApplicationEventPublisher events,
      Clock clock) {
    this.queries = queries;
    this.orders = orders;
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

  /**
   * The customers of one location that staff at a till find by name, phone or email, the latest
   * first. Unlike the admin's list it has the callers who left no email.
   *
   * @param locationId the location, where the staff member works
   * @param typed part of a name, a whole email or phone number, or its last four digits
   * @param limit the most to return
   * @return the customers
   */
  @Transactional(readOnly = true)
  public List<TillCustomer> atTill(UUID locationId, String typed, int limit) {
    PeopleSearch text = PeopleSearch.atTill(typed);
    Stream<TillCustomer> withEmail =
        search(List.of(locationId), text, Segment.ALL, CustomerSort.LAST_ORDER).stream()
            .flatMap(search -> queries.page(search, 0, limit).stream())
            .map(row ->
                new TillCustomer(
                    row.id(),
                    Optional.ofNullable(row.name()),
                    Optional.of(row.email()),
                    row.phone(),
                    row.lastOrderAt()));
    return Stream.concat(
            withEmail,
            queries.callers(locationId, text.pattern(), text.phonePattern(), limit).stream())
        .sorted(Comparator.comparing(TillCustomer::lastOrderAt).reversed())
        .limit(limit)
        .toList();
  }

  /**
   * How to reach a customer of a location, to put on an order that staff take for them.
   *
   * @param locationId the location, where the staff member works
   * @param customerId the id a search gave
   * @return their name, email and phone number
   * @throws DomainException with {@link OrderErrorCode#CUSTOMER_NOT_FOUND} when no customer of the
   *     location has that id
   */
  @Transactional(readOnly = true)
  public OrderCustomer.WalkIn contactAt(UUID locationId, UUID customerId) {
    List<UUID> here = List.of(locationId);
    return busiest(here)
        .flatMap(busiest ->
            queries
                .emailOf(customerId, here)
                .flatMap(email ->
                    queries.one(email, new Scope(here, busiest.currency()), regularSince(now()))))
        .map(row ->
            new OrderCustomer.WalkIn(
                Optional.ofNullable(row.name()), Optional.of(row.email()), row.phone()))
        .or(() -> caller(locationId, customerId))
        .orElseThrow(Customers::notFoundHere);
  }

  /**
   * What a customer of a location had before, to offer it again at the till (KAN-494): their latest
   * orders there, and where the latest delivery went. Each one opened goes in the audit log, with
   * who opened it, because it shows an address.
   *
   * @param locationId the location, where the staff member works
   * @param customerId the id a search gave
   * @return their orders and address
   * @throws DomainException with {@link OrderErrorCode#CUSTOMER_NOT_FOUND} when no customer of the
   *     location has that id
   */
  @Transactional
  public TillHistory historyAt(UUID locationId, UUID customerId) {
    TillHistory history = findHistory(locationId, customerId);
    events.publishEvent(
        new AuditEvent(
            "CUSTOMER_OPENED_AT_TILL",
            AuditEvent.Outcome.SUCCESS,
            null,
            "customer",
            customerId.toString()));
    return history;
  }

  private TillHistory findHistory(UUID locationId, UUID customerId) {
    List<UUID> here = List.of(locationId);
    return queries
        .emailOf(customerId, here)
        .map(email ->
            new TillHistory(
                queries.lastAddress(email, here),
                inOrder(queries.toRepeat(email, here, TILL_ORDERS))))
        .or(() ->
            queries
                .phoneOf(customerId, locationId)
                .map(phone ->
                    new TillHistory(
                        queries.lastAddressOfCaller(phone, locationId),
                        inOrder(queries.toRepeatOfCaller(phone, locationId, TILL_ORDERS)))))
        .orElseThrow(Customers::notFoundHere);
  }

  private List<OrderView> inOrder(List<UUID> ids) {
    Map<UUID, OrderView> found =
        orders.findByIdIn(ids).stream().collect(Collectors.toMap(Order::getId, OrderViews::view));
    return ids.stream().map(found::get).toList();
  }

  private static DomainException notFoundHere() {
    return new DomainException(OrderErrorCode.CUSTOMER_NOT_FOUND, "No customer here has that id.");
  }

  /** Whoever left a phone number and no email, under the name they gave last. */
  private Optional<OrderCustomer.WalkIn> caller(UUID locationId, UUID customerId) {
    return queries
        .phoneOf(customerId, locationId)
        .flatMap(phone -> queries.callers(locationId, NOBODY, phone, 1).stream().findFirst())
        .map(found -> new OrderCustomer.WalkIn(found.name(), Optional.empty(), found.phone()));
  }

  private Optional<CustomerSearch> search(StaffMember staff, CustomerFilter filter) {
    return search(
        locationsOf(staff, filter.locationId()),
        PeopleSearch.of(filter.search().orElse(""), staff.listsContacts()),
        filter.segment(),
        filter.sort());
  }

  private Optional<CustomerSearch> search(
      Collection<UUID> locationIds, PeopleSearch text, Segment segment, CustomerSort sort) {
    return busiest(locationIds)
        .map(busiest -> {
          ZonedDateTime now = now().withZoneSameInstant(zoneOf(busiest.locationId()));
          return new CustomerSearch(
              new Scope(locationIds, busiest.currency()),
              segment.name(),
              text.pattern(),
              text.emailPattern(),
              text.phonePattern(),
              now.withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS).toInstant(),
              regularSince(now),
              REGULAR_ORDERS,
              now.toInstant().minus(NOT_SEEN),
              sort.name());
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

  /**
   * From when orders count towards being a regular.
   *
   * @param now the time at the restaurant
   * @return the time
   */
  static Instant regularSince(ZonedDateTime now) {
    return now.minusMonths(REGULAR_MONTHS).toInstant();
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

  /**
   * What a customer had before at a location.
   *
   * @param lastAddress where their latest delivery went, or empty for none
   * @param orders their latest orders, newest first
   */
  public record TillHistory(Optional<LastAddress> lastAddress, List<OrderView> orders) {}
}

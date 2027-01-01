package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.application.ReportRanges.ReportRange;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Cell;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.CustomTenderRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.ItemRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.PersonDiscountRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.StaffDiscountRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Sums;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.TaxExemptRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.TaxRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.TillPaymentRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Window;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.ReportTransaction;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedCollection;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * When the caller's locations sell, what sells and who comes back (KAN-316), against the period
 * before. Every figure is in the location's own time zone, and an order counts as a sale by the
 * same rule as {@link OrderAnalytics}.
 */
@Service
public class SalesReports {

  /** How many items each list of best sellers holds. */
  static final int BEST_SELLERS = 10;

  /** The most orders without sales tax that a report lists. */
  static final int MAX_TAX_EXEMPT = 1000;

  private static final int HOURS_IN_DAY = 24;
  private static final int SECONDS_IN_MINUTE = 60;
  private static final int SHARE_SCALE = 4;

  private final SalesSummaries sales;
  private final SalesReportQueries queries;
  private final ReportRanges ranges;
  private final AccountNames names;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param sales sums the orders, from the summaries where it can
   * @param queries finds the orders of returning guests
   * @param ranges works out the days and locations
   * @param names names who gave discounts
   * @param clock decides how much of today has passed
   */
  SalesReports(
      SalesSummaries sales,
      SalesReportQueries queries,
      ReportRanges ranges,
      AccountNames names,
      Clock clock) {
    this.sales = sales;
    this.queries = queries;
    this.ranges = ranges;
    this.names = names;
    this.clock = clock;
  }

  /**
   * The report on every order, as {@link #report(StaffMember, Optional, Optional, Optional,
   * SalesFilter)} gives it.
   *
   * @param staff the signed-in owner or manager
   * @param firstDay the first day, or empty for {@value ReportRanges#DEFAULT_DAYS} days up to the
   *     last
   * @param lastDay the last day, or empty for the latest today among the locations reported
   * @param locationId only this location, or empty for all the caller's locations
   * @return the report
   */
  @ReportTransaction
  public SalesReport report(
      StaffMember staff,
      Optional<LocalDate> firstDay,
      Optional<LocalDate> lastDay,
      Optional<UUID> locationId) {
    return report(staff, firstDay, lastDay, locationId, SalesFilter.ALL);
  }

  /**
   * The report for a range of days, with the totals of the period before. That period is the same
   * number of days just before the range; for one day it is the same weekday a week before. While
   * the range is not over, the period before stops at the same time of day too.
   *
   * @param staff the signed-in owner or manager
   * @param firstDay the first day, or empty for {@value ReportRanges#DEFAULT_DAYS} days up to the
   *     last
   * @param lastDay the last day, or empty for the latest today among the locations reported
   * @param locationId only this location, or empty for all the caller's locations
   * @param filter which orders; a guest is a returning one whichever way they ordered before
   * @return the report
   * @throws dev.manish.dishpatch.shared.error.DomainException as {@link OrderAnalytics#daily} does
   */
  @ReportTransaction
  public SalesReport report(
      StaffMember staff,
      Optional<LocalDate> firstDay,
      Optional<LocalDate> lastDay,
      Optional<UUID> locationId,
      SalesFilter filter) {
    ReportRange range = ranges.resolve(staff, firstDay, lastDay, locationId, true);
    long daysBack = ReportRanges.daysBack(range.from(), range.to());
    Instant now = clock.instant();
    // Someone who ordered at another of the caller's locations is not new either.
    Set<UUID> guestLocations = new HashSet<>(range.zones().keySet());
    guestLocations.addAll(ranges.everyLocationOf(staff));
    List<Cell> cells = new ArrayList<>();
    List<Cell> cellsBefore = new ArrayList<>();
    Map<String, Integer> returning = new HashMap<>();
    Map<String, Integer> returningBefore = new HashMap<>();
    Map<String, TaxRow> tax = new HashMap<>();
    Map<String, TaxRow> taxBefore = new HashMap<>();
    List<ItemRow> items = new ArrayList<>();
    List<StaffDiscountRow> staffDiscounts = new ArrayList<>();
    List<PersonDiscountRow> discountsByPerson = new ArrayList<>();
    List<TaxExemptRow> taxExempt = new ArrayList<>();
    List<CustomTenderRow> customTenders = new ArrayList<>();
    List<TillPaymentRow> tillPayments = new ArrayList<>();
    Map<ZoneId, List<UUID>> locationsByZone =
        range.zones().keySet().stream().collect(Collectors.groupingBy(range.zones()::get));
    locationsByZone.forEach((zone, locationIds) -> {
      Window window = window(locationIds, zone, range, 0, now, filter);
      Window before = window(locationIds, zone, range, daysBack, now, filter);
      cells.addAll(sales.cells(window, zone));
      cellsBefore.addAll(sales.cells(before, zone));
      items.addAll(sales.items(window, zone));
      staffDiscounts.addAll(queries.staffDiscounts(window));
      discountsByPerson.addAll(queries.discountsByPerson(window));
      taxExempt.addAll(queries.taxExempt(window, MAX_TAX_EXEMPT));
      customTenders.addAll(queries.customTenders(window));
      tillPayments.addAll(queries.tillPayments(window));
      queries
          .returningOrders(window, guestLocations)
          .forEach((currency, orders) -> returning.merge(currency, orders, Integer::sum));
      queries
          .returningOrders(before, guestLocations)
          .forEach((currency, orders) -> returningBefore.merge(currency, orders, Integer::sum));
      queries.tax(window).forEach((currency, sum) -> tax.merge(currency, sum, TaxRow::plus));
      queries.tax(before).forEach((currency, sum) -> taxBefore.merge(currency, sum, TaxRow::plus));
    });
    Map<DayOfWeek, Long> weekdays =
        range
            .from()
            .datesUntil(range.to().plusDays(1))
            .filter(day -> started(day, range, now))
            .collect(Collectors.groupingBy(LocalDate::getDayOfWeek, Collectors.counting()));
    return new SalesReport(
        range.from(),
        range.to(),
        range.from().minusDays(daysBack),
        range.to().minusDays(daysBack),
        Stream.of(cells, cellsBefore)
            .flatMap(List::stream)
            .map(Cell::currency)
            .collect(Collectors.toCollection(TreeSet::new))
            .stream()
            .map(currency -> {
              List<Cell> mine = in(currency, cells);
              return currencyReport(
                  currency,
                  mine,
                  Totals.of(
                      sum(mine, cell -> true),
                      tax.getOrDefault(currency, TaxRow.NONE),
                      returning.getOrDefault(currency, 0)),
                  Totals.of(
                      sum(in(currency, cellsBefore), cell -> true),
                      taxBefore.getOrDefault(currency, TaxRow.NONE),
                      returningBefore.getOrDefault(currency, 0)),
                  items,
                  staffDiscounts,
                  byPerson(currency, discountsByPerson),
                  taxExempt.stream()
                      .filter(order -> order.currency().equals(currency))
                      .sorted(Comparator.comparing(TaxExemptRow::placedAt).reversed())
                      .limit(MAX_TAX_EXEMPT)
                      .map(TaxExemptOrder::of)
                      .toList(),
                  customTenders,
                  tillPayments,
                  weekdays);
            })
            .toList());
  }

  /**
   * The zone a report counts a location's days in.
   *
   * @param locationId the location
   * @return its own zone, or New York's once it is archived
   */
  public ZoneId zoneOf(UUID locationId) {
    return ranges.zoneOf(locationId);
  }

  /** The range moved back some days, up to now moved back as far. */
  private static Window window(
      Collection<UUID> locationIds,
      ZoneId zone,
      ReportRange range,
      long daysBack,
      Instant now,
      SalesFilter filter) {
    Instant start = range.from().minusDays(daysBack).atStartOfDay(zone).toInstant();
    Instant end = range.to().plusDays(1).atStartOfDay(zone).toInstant();
    return new Window(
        locationIds,
        start,
        now.isBefore(end)
            ? now.atZone(zone).minusDays(daysBack).toInstant()
            : range.to().plusDays(1 - daysBack).atStartOfDay(zone).toInstant(),
        filter);
  }

  private static boolean started(LocalDate day, ReportRange range, Instant now) {
    return range.zones().values().stream()
        .anyMatch(zone -> !day.atStartOfDay(zone).toInstant().isAfter(now));
  }

  private static CurrencyReport currencyReport(
      String currency,
      List<Cell> mine,
      Totals totals,
      Totals previous,
      List<ItemRow> items,
      List<StaffDiscountRow> staffDiscounts,
      List<PersonDiscounts> discountsByPerson,
      List<TaxExemptOrder> taxExempt,
      List<CustomTenderRow> customTenders,
      List<TillPaymentRow> tillPayments,
      Map<DayOfWeek, Long> weekdays) {
    List<Item> sold = merged(items.stream().filter(item -> item.currency().equals(currency)));
    return new CurrencyReport(
        currency,
        totals,
        previous,
        IntStream.range(0, HOURS_IN_DAY)
            .mapToObj(hour -> new HourSales(hour, slice(mine, cell -> cell.hour() == hour)))
            .toList(),
        Arrays.stream(DayOfWeek.values())
            .map(day ->
                new WeekdaySales(
                    day,
                    Math.toIntExact(weekdays.getOrDefault(day, 0L)),
                    slice(mine, cell -> cell.weekday() == day)))
            .toList(),
        weekdayHours(mine),
        Arrays.stream(Fulfillment.values())
            // Orders to eat in have a row once a restaurant takes any (KAN-366).
            .filter(fulfillment ->
                fulfillment != Fulfillment.FOR_HERE
                    || mine.stream().anyMatch(cell -> cell.fulfillment() == fulfillment))
            .map(fulfillment ->
                new FulfillmentSales(
                    fulfillment, slice(mine, cell -> cell.fulfillment() == fulfillment)))
            .toList(),
        Arrays.stream(PaymentMethod.values())
            // Cash taken at a till has a row once a restaurant takes any (KAN-375).
            .filter(method ->
                method.offeredAtCheckout()
                    || mine.stream().anyMatch(cell -> cell.paymentMethod() == method))
            .map(method ->
                new PaymentMethodSales(method, slice(mine, cell -> cell.paymentMethod() == method)))
            .toList(),
        Arrays.stream(OrderChannel.values())
            // Tills and apps have a row once a restaurant has orders from them (KAN-379).
            .filter(channel ->
                channel == OrderChannel.WEBSITE
                    || mine.stream().anyMatch(cell -> cell.channel() == channel))
            .map(channel ->
                new ChannelSales(channel, slice(mine, cell -> cell.channel() == channel)))
            .toList(),
        byReason(currency, staffDiscounts),
        discountsByPerson,
        taxExempt,
        byName(currency, customTenders),
        byWay(currency, tillPayments),
        best(sold, totals, Comparator.comparingInt(Item::sold).thenComparing(Item::foodSales)),
        best(sold, totals, Comparator.comparing(Item::foodSales).thenComparingInt(Item::sold)));
  }

  /** What each staff member took off, whoever gave most first. */
  private List<PersonDiscounts> byPerson(String currency, List<PersonDiscountRow> rows) {
    return rows.stream()
        .filter(row -> row.currency().equals(currency))
        .collect(Collectors.toMap(PersonDiscountRow::person, row -> row, PersonDiscountRow::plus))
        .values()
        .stream()
        .sorted(Comparator.comparing(PersonDiscountRow::amount).reversed())
        .map(row ->
            new PersonDiscounts(
                row.person(),
                row.person().flatMap(names::ofUser),
                row.orders(),
                row.amount(),
                row.wholeOrders(),
                row.dishes(),
                row.freeDishes(),
                row.freeAmount()))
        .toList();
  }

  /** What staff took off, the reason that cost most first. */
  private static List<StaffDiscountSales> byReason(String currency, List<StaffDiscountRow> rows) {
    return rows.stream()
        .filter(row -> row.currency().equals(currency))
        .collect(Collectors.groupingBy(StaffDiscountRow::reason))
        .entrySet()
        .stream()
        .map(reason ->
            new StaffDiscountSales(
                reason.getKey(),
                reason.getValue().stream().mapToInt(StaffDiscountRow::orders).sum(),
                reason.getValue().stream()
                    .map(StaffDiscountRow::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)))
        .sorted(
            Comparator.comparing(StaffDiscountSales::amount)
                .reversed()
                .thenComparing(StaffDiscountSales::reason))
        .toList();
  }

  /**
   * What was paid with the locations' own ways to pay, the most first. Each goes by the newest name
   * it was paid under, and two locations' that share a name are one.
   */
  private static List<CustomTenderSales> byName(String currency, List<CustomTenderRow> rows) {
    Map<UUID, String> names =
        rows.stream()
            .sorted(Comparator.comparing(CustomTenderRow::lastPaid))
            .collect(
                Collectors.toMap(
                    CustomTenderRow::tenderId, CustomTenderRow::name, (older, newer) -> newer));
    Map<String, List<CustomTenderRow>> named =
        rows.stream()
            .filter(row -> row.currency().equals(currency))
            .collect(
                Collectors.groupingBy(
                    row -> names.get(row.tenderId()),
                    () -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER),
                    Collectors.toList()));
    return named.entrySet().stream()
        .map(tender -> new CustomTenderSales(tender.getKey(), Slice.ofTender(tender.getValue())))
        .sorted(
            Comparator.comparing((CustomTenderSales tender) -> tender.sales().sales())
                .reversed()
                .thenComparing(CustomTenderSales::name))
        .toList();
  }

  /** What tills took, by the way each payment was made, the most first. */
  private static List<TillPaymentSales> byWay(String currency, List<TillPaymentRow> rows) {
    return rows.stream()
        .filter(row -> row.currency().equals(currency))
        .map(TillPaymentSales::of)
        // Two locations' own ways to pay that share a name are one, and so is a way in two zones.
        .collect(
            Collectors.toMap(
                sales -> Map.entry(sales.type(), sales.tenderName().orElse("")),
                Function.identity(),
                TillPaymentSales::plus))
        .values()
        .stream()
        .sorted(
            Comparator.comparing(TillPaymentSales::amount)
                .reversed()
                .thenComparing(TillPaymentSales::type)
                .thenComparing(sales -> sales.tenderName().orElse("")))
        .toList();
  }

  private static List<Cell> in(String currency, List<Cell> cells) {
    return cells.stream().filter(cell -> cell.currency().equals(currency)).toList();
  }

  private static List<WeekdayHourSales> weekdayHours(List<Cell> cells) {
    return Arrays.stream(DayOfWeek.values())
        .flatMap(day ->
            IntStream.range(0, HOURS_IN_DAY)
                .mapToObj(hour ->
                    new WeekdayHourSales(
                        day,
                        hour,
                        slice(cells, cell -> cell.weekday() == day && cell.hour() == hour))))
        .filter(cell -> cell.sales().orders() > 0)
        .toList();
  }

  private static Sums sum(List<Cell> cells, Predicate<Cell> which) {
    return cells.stream().filter(which).map(Cell::sums).reduce(Sums.NONE, Sums::plus);
  }

  private static Slice slice(List<Cell> cells, Predicate<Cell> which) {
    return Slice.of(sum(cells, which));
  }

  /**
   * One entry per menu item, under the newest name it was sold as. What staff named themselves is
   * told by that name.
   */
  private static List<Item> merged(Stream<ItemRow> rows) {
    return rows
        .sorted(Comparator.comparing(ItemRow::lastSold))
        .collect(
            Collectors.groupingBy(
                row -> row.menuItemId() == null ? row.name() : row.menuItemId(),
                Collectors.toCollection(ArrayList::new)))
        .values()
        .stream()
        .map(Item::of)
        .toList();
  }

  private static List<BestSeller> best(List<Item> items, Totals totals, Comparator<Item> by) {
    return items.stream()
        .sorted(by.reversed().thenComparing(Item::name))
        .limit(BEST_SELLERS)
        .map(item ->
            new BestSeller(
                item.menuItemId(),
                item.name(),
                item.sold(),
                item.foodSales(),
                totals.foodSales().signum() == 0
                    ? BigDecimal.ZERO
                    : item.foodSales()
                        .divide(totals.foodSales(), SHARE_SCALE, RoundingMode.HALF_UP)))
        .toList();
  }

  private static BigDecimal average(BigDecimal sum, int count, int scale) {
    return count == 0
        ? BigDecimal.ZERO
        : sum.divide(BigDecimal.valueOf(count), scale, RoundingMode.HALF_UP);
  }

  /** What was sold of one item. */
  private record Item(@Nullable UUID menuItemId, String name, int sold, BigDecimal foodSales) {

    static Item of(SequencedCollection<ItemRow> rows) {
      ItemRow newest = rows.getLast();
      return new Item(
          newest.menuItemId(),
          newest.name(),
          rows.stream().mapToInt(ItemRow::sold).sum(),
          rows.stream().map(ItemRow::foodSales).reduce(BigDecimal.ZERO, BigDecimal::add));
    }
  }

  /**
   * A sales report.
   *
   * @param from the first day
   * @param to the last day
   * @param previousFrom the first day of the period it is compared with
   * @param previousTo the last day of that period
   * @param currencies the figures, one per currency that had orders in either period
   */
  public record SalesReport(
      LocalDate from,
      LocalDate to,
      LocalDate previousFrom,
      LocalDate previousTo,
      List<CurrencyReport> currencies) {}

  /**
   * The figures in one currency.
   *
   * @param currency the currency code
   * @param totals the whole range
   * @param previous the whole period before
   * @param byHour all 24 hours of the day
   * @param byWeekday Monday to Sunday
   * @param byWeekdayAndHour the hours of each weekday that had orders
   * @param byFulfillment pickup, delivery and, once there are any, orders to eat in
   * @param byPaymentMethod each way to pay
   * @param byChannel the website and, once there are any orders from them, tills and apps
   * @param staffDiscounts what staff took off, by reason; empty for nothing
   * @param discountsByPerson the same by who took it off; empty for nothing
   * @param taxExempt the orders without sales tax because their buyer is exempt, newest first and
   *     at most {@link #MAX_TAX_EXEMPT}; empty for none (KAN-491)
   * @param customTenders what was paid with the locations' own ways to pay, together the {@link
   *     PaymentMethod#CUSTOM_TENDER} of {@code byPaymentMethod}; empty for nothing (KAN-461)
   * @param tillPayments what tills took, by the way each payment was made, so an order paid in
   *     several ways counts with each; empty for nothing
   * @param topByQuantity the items sold most often
   * @param topBySales the items that brought in most
   */
  public record CurrencyReport(
      String currency,
      Totals totals,
      Totals previous,
      List<HourSales> byHour,
      List<WeekdaySales> byWeekday,
      List<WeekdayHourSales> byWeekdayAndHour,
      List<FulfillmentSales> byFulfillment,
      List<PaymentMethodSales> byPaymentMethod,
      List<ChannelSales> byChannel,
      List<StaffDiscountSales> staffDiscounts,
      List<PersonDiscounts> discountsByPerson,
      List<TaxExemptOrder> taxExempt,
      List<CustomTenderSales> customTenders,
      List<TillPaymentSales> tillPayments,
      List<BestSeller> topByQuantity,
      List<BestSeller> topBySales) {}

  /**
   * An order without sales tax, for a buyer who is exempt from it (KAN-491).
   *
   * @param orderId the order
   * @param orderNumber the number people call it by
   * @param placedAt when it was placed
   * @param name who bought
   * @param number the number of their exemption certificate
   * @param foodSales its food and drink after discounts
   * @param refunded what was given back of it
   */
  public record TaxExemptOrder(
      UUID orderId,
      String orderNumber,
      Instant placedAt,
      String name,
      String number,
      BigDecimal foodSales,
      BigDecimal refunded) {

    private static TaxExemptOrder of(TaxExemptRow row) {
      return new TaxExemptOrder(
          row.orderId(),
          row.orderNumber(),
          row.placedAt(),
          row.name(),
          row.number(),
          row.foodSales(),
          row.refunded());
    }
  }

  /**
   * What a period came to.
   *
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param tax the tax charged on them, before refunds
   * @param deliveryServiceTax the part of it on orders paid to a delivery service, which in most
   *     states collects that tax and pays it itself
   * @param taxExemptSales the part of {@code foodSales} without sales tax because the buyer is
   *     exempt from it
   * @param tips the tips on them, before refunds
   * @param serviceCharges the service charges on them, before tax and refunds
   * @param averageOrder {@code foodSales} for each order
   * @param returningGuestOrders orders from guests who had ordered there before
   * @param newGuests guests who ordered there for the first time; an order taken at a till without
   *     the guest's details is in neither
   * @param promoCodeOrders orders with a promo code
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on the period's orders
   * @param averageMinutesToReady from a new order to ready, for orders for right away; empty when
   *     none was made ready
   */
  public record Totals(
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal tax,
      BigDecimal deliveryServiceTax,
      BigDecimal taxExemptSales,
      BigDecimal tips,
      BigDecimal serviceCharges,
      BigDecimal averageOrder,
      int returningGuestOrders,
      int newGuests,
      int promoCodeOrders,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      Optional<Integer> averageMinutesToReady) {

    static Totals of(Sums sums, TaxRow tax, int returningOrders) {
      return new Totals(
          sums.orders(),
          sums.sales(),
          sums.foodSales(),
          tax.tax(),
          tax.deliveryServiceTax(),
          tax.exemptSales(),
          tax.tips(),
          tax.serviceCharges(),
          average(sums.foodSales(), sums.orders(), 2),
          returningOrders,
          // A guest's first order is the only one that is not from a returning guest.
          sums.orders() - tax.walkIns() - returningOrders,
          sums.promoOrders(),
          sums.cancelledOrders(),
          sums.cancelledAmount(),
          sums.refunded(),
          sums.readyOrders() == 0
              ? Optional.empty()
              : Optional.of(
                  average(
                          sums.readySeconds(),
                          Math.multiplyExact(sums.readyOrders(), SECONDS_IN_MINUTE),
                          0)
                      .intValueExact()));
    }
  }

  /**
   * The sales of a part of the orders.
   *
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   * @param refunded money given back on them, in cash for an order paid in cash at a till
   */
  public record Slice(
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder,
      BigDecimal refunded) {

    static Slice of(Sums sums) {
      return new Slice(
          sums.orders(),
          sums.sales(),
          sums.foodSales(),
          average(sums.foodSales(), sums.orders(), 2),
          sums.refunded());
    }

    static Slice ofTender(List<CustomTenderRow> rows) {
      int orders = rows.stream().mapToInt(CustomTenderRow::orders).sum();
      BigDecimal foodSales = total(rows, CustomTenderRow::foodSales);
      return new Slice(
          orders,
          total(rows, CustomTenderRow::sales),
          foodSales,
          average(foodSales, orders, 2),
          total(rows, CustomTenderRow::refunded));
    }

    private static BigDecimal total(
        List<CustomTenderRow> rows, Function<CustomTenderRow, BigDecimal> amount) {
      return rows.stream().map(amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
  }

  /**
   * What was paid with one of the locations' own ways to pay.
   *
   * @param name what it is called
   * @param sales the orders paid with it
   */
  public record CustomTenderSales(String name, Slice sales) {}

  /**
   * What tills took in one way, to compare with the card machine's own total and the drawers.
   *
   * @param type what the payments were made with
   * @param tenderName what the location's own way to pay is called; empty for any other
   * @param payments how many
   * @param amount what they came to, tips included, before refunds
   * @param tips the tips in it
   * @param refunded what was refunded of them
   */
  public record TillPaymentSales(
      OrderTender.Type type,
      Optional<String> tenderName,
      int payments,
      BigDecimal amount,
      BigDecimal tips,
      BigDecimal refunded) {

    private static TillPaymentSales of(TillPaymentRow row) {
      return new TillPaymentSales(
          // The payment module calls the card machine by its own name; the rest are the same.
          row.paidWith().equals("CARD_MACHINE")
              ? OrderTender.Type.CARD
              : OrderTender.Type.valueOf(row.paidWith()),
          Optional.ofNullable(row.tenderName()),
          row.payments(),
          row.amount(),
          row.tips(),
          row.refunded());
    }

    private TillPaymentSales plus(TillPaymentSales more) {
      return new TillPaymentSales(
          type,
          tenderName,
          payments + more.payments,
          amount.add(more.amount),
          tips.add(more.tips),
          refunded.add(more.refunded));
    }
  }

  /**
   * One hour of the day.
   *
   * @param hour the local hour, from 0
   * @param sales what was ordered in it
   */
  public record HourSales(int hour, Slice sales) {}

  /**
   * One day of the week.
   *
   * @param weekday the local weekday
   * @param days how many of them the range has had so far
   * @param sales what was ordered on them
   */
  public record WeekdaySales(DayOfWeek weekday, int days, Slice sales) {}

  /**
   * One hour of one day of the week.
   *
   * @param weekday the local weekday
   * @param hour the local hour, from 0
   * @param sales what was ordered in it
   */
  public record WeekdayHourSales(DayOfWeek weekday, int hour, Slice sales) {}

  /**
   * Pickup or delivery.
   *
   * @param fulfillment which
   * @param sales its orders
   */
  public record FulfillmentSales(Fulfillment fulfillment, Slice sales) {}

  /**
   * One way to pay.
   *
   * @param paymentMethod which
   * @param sales the orders paid that way
   */
  public record PaymentMethodSales(PaymentMethod paymentMethod, Slice sales) {}

  /**
   * One way to order (KAN-379).
   *
   * @param channel which
   * @param sales the orders placed that way
   */
  public record ChannelSales(OrderChannel channel, Slice sales) {}

  /**
   * What staff took off orders for one reason (KAN-376).
   *
   * @param reason why
   * @param orders how many orders that were not cancelled
   * @param amount what came off them, before tax
   */
  public record StaffDiscountSales(GivenDiscount.Reason reason, int orders, BigDecimal amount) {}

  /**
   * What one staff member took off orders and dishes.
   *
   * @param person who, or empty for discounts from before orders kept that
   * @param name their name, or empty when the restaurant has no such account any more
   * @param orders how many orders it came off
   * @param amount all that came off, before tax
   * @param wholeOrders the part of it that came off whole orders
   * @param dishes the part that came off dishes that still cost something
   * @param freeDishes how many dishes they gave away
   * @param freeAmount what those cost
   */
  public record PersonDiscounts(
      Optional<UUID> person,
      Optional<String> name,
      int orders,
      BigDecimal amount,
      BigDecimal wholeOrders,
      BigDecimal dishes,
      int freeDishes,
      BigDecimal freeAmount) {}

  /**
   * An item that sold well.
   *
   * @param menuItemId the item, or {@code null} for one that staff named and priced themselves
   * @param name its newest name on the orders
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   * @param shareOfSales their part of all food and drink sold, from 0 to 1
   */
  public record BestSeller(
      @Nullable UUID menuItemId,
      String name,
      int sold,
      BigDecimal foodSales,
      BigDecimal shareOfSales) {}
}

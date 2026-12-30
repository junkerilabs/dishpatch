package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries.DayRow;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Cell;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.ItemRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Window;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * Adds up orders for the sales reports, from the daily summaries where they can be used and from
 * the orders for every other day, today included (KAN-186). Both add up the same, so a report never
 * depends on which summaries exist.
 */
@Component
class SalesSummaries {

  private final SalesDayQueries days;
  private final OrderAnalyticsQueries dailyOrders;
  private final SalesReportQueries orders;

  /**
   * Creates the helper.
   *
   * @param days the summaries
   * @param dailyOrders sums the orders per day
   * @param orders sums the orders by hour and item
   */
  SalesSummaries(
      SalesDayQueries days, OrderAnalyticsQueries dailyOrders, SalesReportQueries orders) {
    this.days = days;
    this.dailyOrders = dailyOrders;
    this.orders = orders;
  }

  /**
   * One location's orders per local day.
   *
   * @param location the location
   * @param zone its time zone
   * @param from the first day
   * @param to the last day
   * @param filter which orders
   * @return a row for each day, fulfillment and currency that had orders
   */
  List<DayRow> daily(UUID location, ZoneId zone, LocalDate from, LocalDate to, SalesFilter filter) {
    List<LocalDate> ready = days.readyDays(List.of(location), zone, from, to);
    List<DayRow> rows = new ArrayList<>();
    if (!ready.isEmpty()) {
      rows.addAll(days.daily(location, ready, filter));
    }
    for (Run run : gaps(from, to, ready)) {
      rows.addAll(dailyOrders.daily(location, zone, run.first(), run.last(), filter));
    }
    return rows;
  }

  /**
   * Orders by the weekday and hour they were placed.
   *
   * @param window the locations and times, from the start of a local day
   * @param zone the time zone all of the locations are in
   * @return the sums; the same hour can come more than once
   */
  List<Cell> cells(Window window, ZoneId zone) {
    return addUp(
        window,
        zone,
        (locations, ready) -> days.cells(locations, ready, window.filter()),
        part -> orders.cells(part, zone));
  }

  /**
   * What was sold, per item and the name it had. The summaries keep the items of all orders
   * together, so those of some orders are added up from the orders themselves.
   *
   * @param window the locations and times, from the start of a local day
   * @param zone the time zone all of the locations are in
   * @return the items; the same one can come more than once
   */
  List<ItemRow> items(Window window, ZoneId zone) {
    return window.filter().equals(SalesFilter.ALL)
        ? addUp(window, zone, days::items, orders::items)
        : orders.items(window);
  }

  private <T> List<T> addUp(
      Window window,
      ZoneId zone,
      BiFunction<Collection<UUID>, Collection<LocalDate>, List<T>> fromSummaries,
      Function<Window, List<T>> fromOrders) {
    LocalDate from = window.start().atZone(zone).toLocalDate();
    // The day the window ends in, which is over only when the window ends at its midnight.
    LocalDate endsIn = window.end().atZone(zone).toLocalDate();
    LocalDate lastWhole = endsIn.minusDays(1);
    LocalDate to = window.end().equals(startOf(endsIn, zone)) ? lastWhole : endsIn;
    List<LocalDate> ready = days.readyDays(window.locationIds(), zone, from, lastWhole);
    List<T> rows = new ArrayList<>();
    if (!ready.isEmpty()) {
      rows.addAll(fromSummaries.apply(window.locationIds(), ready));
    }
    for (Run run : gaps(from, to, ready)) {
      Instant end = startOf(run.last().plusDays(1), zone);
      rows.addAll(
          fromOrders.apply(
              new Window(
                  window.locationIds(),
                  startOf(run.first(), zone),
                  end.isAfter(window.end()) ? window.end() : end,
                  window.filter())));
    }
    return rows;
  }

  private static Instant startOf(LocalDate day, ZoneId zone) {
    return day.atStartOfDay(zone).toInstant();
  }

  /** The stretches of days between two days that are not ready. */
  private static List<Run> gaps(LocalDate from, LocalDate to, Collection<LocalDate> ready) {
    Set<LocalDate> skip = new HashSet<>(ready);
    List<Run> runs = new ArrayList<>();
    LocalDate first = null;
    for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
      if (skip.contains(day)) {
        if (first != null) {
          runs.add(new Run(first, day.minusDays(1)));
          first = null;
        }
      } else if (first == null) {
        first = day;
      }
    }
    if (first != null) {
      runs.add(new Run(first, to));
    }
    return runs;
  }

  /** Days in a row, first and last included. */
  private record Run(LocalDate first, LocalDate last) {}
}

package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Window;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Adds up each location's days once they are over (KAN-186). A change to an order of such a day
 * makes the day stale in the same transaction ({@link SalesDayChanges}), and it is added up again
 * right after. The nightly run adds up yesterday, whatever is missing or stale, and the last week
 * once more, which puts right any change that went around the application.
 */
@Service
public class SalesDays {

  /** How far back days are added up: a report's longest range and the same again before it. */
  static final int KEPT_DAYS = 2 * ReportRanges.MAX_DAYS;

  /** How many recent days the nightly run adds up again even when nothing seems wrong. */
  static final int CHECKED_DAYS = 7;

  /** An order placed just before midnight may be saved just after, so a day waits this long. */
  static final Duration SETTLE = Duration.ofHours(1);

  private static final Logger LOG = LoggerFactory.getLogger(SalesDays.class);

  private final SalesDayQueries days;
  private final SalesReportQueries orders;
  private final ReportRanges ranges;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param days keeps the summaries
   * @param orders sums the orders
   * @param ranges knows each location's zone
   * @param transactionManager adds up each day in its own transaction
   * @param clock decides which days are over
   */
  SalesDays(
      SalesDayQueries days,
      SalesReportQueries orders,
      ReportRanges ranges,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.days = days;
    this.orders = orders;
    this.ranges = ranges;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  /**
   * Adds up one day of a location from its orders. Running it again gives the same.
   *
   * @param location the location
   * @param day the local day
   */
  public void addUp(UUID location, LocalDate day) {
    addUp(location, ranges.zoneOf(location), day);
  }

  private void addUp(UUID location, ZoneId zone, LocalDate day) {
    Window window =
        new Window(
            List.of(location),
            day.atStartOfDay(zone).toInstant(),
            day.plusDays(1).atStartOfDay(zone).toInstant(),
            SalesFilter.ALL);
    transactions.executeWithoutResult(status -> {
      days.lockAsStale(location, zone, day);
      days.replace(location, zone, day, orders.cells(window, zone), orders.items(window));
    });
  }

  /** Adds up what the bound tenant's summaries miss, and the last days once more. */
  public void repair() {
    Instant now = clock.instant();
    int added = 0;
    for (Map.Entry<UUID, Instant> location : days.firstOrders().entrySet()) {
      ZoneId zone = ranges.zoneOf(location.getKey());
      LocalDate last = now.minus(SETTLE).atZone(zone).toLocalDate().minusDays(1);
      LocalDate from = last.minusDays(KEPT_DAYS - 1L);
      LocalDate firstOrder = location.getValue().atZone(zone).toLocalDate();
      if (firstOrder.isAfter(from)) {
        from = firstOrder;
      }
      Set<LocalDate> ready =
          new HashSet<>(days.readyDays(List.of(location.getKey()), zone, from, last));
      LocalDate recheckFrom = last.minusDays(CHECKED_DAYS - 1L);
      for (LocalDate day = from; !day.isAfter(last); day = day.plusDays(1)) {
        if (!ready.contains(day) || !day.isBefore(recheckFrom)) {
          addUp(location.getKey(), zone, day);
          added++;
        }
      }
    }
    LOG.info("Added up {} days of sales", added);
  }
}

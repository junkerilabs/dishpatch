package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries.DayRow;
import dev.manish.dishpatch.timeclock.NetSales;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads a location's sales per day from where the sales reports have them. */
@Service
class NetSalesOfDays implements NetSales {

  private final SalesSummaries sales;

  /**
   * Creates the service.
   *
   * @param sales sums the orders, from the summaries where it can
   */
  NetSalesOfDays(SalesSummaries sales) {
    this.sales = sales;
  }

  @Override
  @Transactional(readOnly = true)
  public Map<LocalDate, BigDecimal> byDay(
      UUID locationId, ZoneId zone, Currency currency, LocalDate from, LocalDate to) {
    return sales.daily(locationId, zone, from, to, SalesFilter.ALL).stream()
        .filter(row -> row.currency().equals(currency.getCurrencyCode()))
        .collect(Collectors.toMap(DayRow::day, DayRow::foodSales, BigDecimal::add));
  }
}

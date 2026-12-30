package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.ReportRanges.ReportRange;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries.DayRow;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.ReportTransaction;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Order counts and sales per day for owners and managers (KAN-212), each location's days in its own
 * time zone. Managers see only their locations (BR-007); owners see every location that had orders.
 */
@Service
public class OrderAnalytics {

  private final SalesSummaries sales;
  private final ReportRanges ranges;

  /**
   * Creates the service.
   *
   * @param sales sums the orders, from the summaries where it can
   * @param ranges works out the days and locations
   */
  OrderAnalytics(SalesSummaries sales, ReportRanges ranges) {
    this.sales = sales;
    this.ranges = ranges;
  }

  /**
   * The days of a range at the locations the caller may see.
   *
   * @param staff the signed-in owner or manager
   * @param firstDay the first day, or empty for {@value ReportRanges#DEFAULT_DAYS} days up to the
   *     last
   * @param lastDay the last day, or empty for the latest today among the locations reported
   * @param locationId only this location, or empty for all the caller's locations
   * @param filter which orders
   * @return a row per location, day and fulfillment that had orders, by day then location
   * @throws DomainException with {@link OrderErrorCode#REPORT_RANGE_INVALID} for a range that ends
   *     before it starts or is longer than {@value ReportRanges#MAX_DAYS} days, or with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when a
   *     manager names a location they do not manage
   */
  @ReportTransaction
  public List<LocationDay> daily(
      StaffMember staff,
      Optional<LocalDate> firstDay,
      Optional<LocalDate> lastDay,
      Optional<UUID> locationId,
      SalesFilter filter) {
    ReportRange range = ranges.resolve(staff, firstDay, lastDay, locationId, false);
    List<LocationDay> days = new ArrayList<>();
    for (Map.Entry<UUID, ZoneId> entry : range.zones().entrySet()) {
      UUID location = entry.getKey();
      ZoneId zone = entry.getValue();
      for (DayRow row : sales.daily(location, zone, range.from(), range.to(), filter)) {
        days.add(
            new LocationDay(
                location,
                row.day(),
                row.fulfillment(),
                row.currency(),
                row.orders(),
                row.sales(),
                row.foodSales(),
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
   * One location's orders of one fulfillment on one local day.
   *
   * @param locationId the location
   * @param day the day in the location's zone
   * @param fulfillment pickup, delivery or for here
   * @param currency the orders' currency code
   * @param orders orders that count as sales: not cancelled, and paid if paid by card
   * @param sales what those orders came to
   * @param foodSales their food and drink after discounts, before tax, tips and fees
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
      BigDecimal foodSales,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      int cateringOrders,
      BigDecimal cateringSales) {}
}

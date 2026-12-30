package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Sums one location's orders per day in its own time zone (KAN-212), in one aggregate statement on
 * the orders by location and time index. Cancelled orders and refunds are counted apart from sales,
 * and a card order whose payment never arrived is no sale.
 *
 * <p>The statement is standard SQL with bound values, except AT TIME ZONE for the local day. A
 * portable form needs each order's local day stored when it is placed; that belongs with the
 * post-launch card that moves all queries to portable SQL.
 */
@Repository
public class OrderAnalyticsQueries {

  // Standard SQL apart from AT TIME ZONE, which turns each order's time into the location's local
  // day; no portable SQL does that, so it is the one database-specific part (see the class notes).
  static final String DAILY =
      """
      SELECT day,
             fulfillment,
             currency,
             SUM(CASE WHEN counted = 1 THEN 1 ELSE 0 END) AS orders,
             COALESCE(SUM(CASE WHEN counted = 1 THEN total END), 0) AS sales,
             COALESCE(SUM(CASE WHEN counted = 1 THEN subtotal - discount END), 0) AS food_sales,
             SUM(CASE WHEN cancelled = 1 THEN 1 ELSE 0 END) AS cancelled_orders,
             COALESCE(SUM(CASE WHEN cancelled = 1 THEN total END), 0) AS cancelled_amount,
             COALESCE(SUM(refunded_amount), 0) AS refunded,
             SUM(CASE WHEN counted = 1 AND catering_date IS NOT NULL THEN 1 ELSE 0 END)
                 AS catering_orders,
             COALESCE(SUM(CASE WHEN counted = 1 AND catering_date IS NOT NULL THEN total END), 0)
                 AS catering_sales
        FROM (SELECT CAST(o.placed_at AT TIME ZONE :zone AS DATE) AS day,
                     o.fulfillment,
                     o.currency,
                     o.total,
                     o.subtotal,
                     o.discount,
                     o.refunded_amount,
                     o.catering_date,
                     CASE WHEN o.status = 'CANCELLED' THEN 1 ELSE 0 END AS cancelled,
                     CASE WHEN o.status <> 'CANCELLED'
                           AND NOT (o.payment_method = 'ONLINE'
                                    AND o.payment_status IN ('PENDING', 'FAILED'))
                          THEN 1 ELSE 0 END AS counted
                FROM orders o
               WHERE o.tenant_id = :tenantId
                 AND o.location_id = :locationId
                 AND o.placed_at >= :fromInstant
                 AND o.placed_at < :toInstant
                 AND o.channel IN (:channels)
                 AND o.payment_method IN (:paymentMethods)) AS o
       GROUP BY day, fulfillment, currency
       ORDER BY day, fulfillment, currency
      """;

  static final String LOCATIONS_WITH_ORDERS =
      """
      SELECT DISTINCT location_id FROM orders
       WHERE tenant_id = :tenantId AND placed_at >= :fromInstant AND placed_at < :toInstant
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the bound tenant
   */
  public OrderAnalyticsQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * One location's orders per local day, from the start of one day to the end of another.
   *
   * @param locationId the location
   * @param zone the location's time zone
   * @param from the first day, in that zone
   * @param to the last day, in that zone
   * @param filter which orders
   * @return a row for each day, fulfillment and currency that had orders, oldest first
   */
  @BoundedResult("three rows a day, one per fulfillment, and callers cap the range at 366 days")
  public List<DayRow> daily(
      UUID locationId, ZoneId zone, LocalDate from, LocalDate to, SalesFilter filter) {
    Instant start = from.atStartOfDay(zone).toInstant();
    Instant end = to.plusDays(1).atStartOfDay(zone).toInstant();
    return SalesReportQueries.filtered(jdbc.sql(DAILY), filter)
        .param("zone", zone.getId())
        .param("locationId", locationId)
        .param("fromInstant", Timestamp.from(start))
        .param("toInstant", Timestamp.from(end))
        .query((rs, row) -> day(rs))
        .list();
  }

  /** One row of {@link #DAILY}, or of the summaries, which name their columns the same. */
  static DayRow day(ResultSet rs) throws SQLException {
    return new DayRow(
        rs.getObject("day", LocalDate.class),
        Fulfillment.valueOf(rs.getString("fulfillment")),
        rs.getString("currency"),
        rs.getInt("orders"),
        rs.getBigDecimal("sales"),
        rs.getBigDecimal("food_sales"),
        rs.getInt("cancelled_orders"),
        rs.getBigDecimal("cancelled_amount"),
        rs.getBigDecimal("refunded"),
        rs.getInt("catering_orders"),
        rs.getBigDecimal("catering_sales"));
  }

  /**
   * The locations that had orders between two times, for an owner's report across all of them.
   *
   * @param start the first moment
   * @param end the moment after the last
   * @return the locations
   */
  @BoundedResult("one row per location of the restaurant")
  public List<UUID> locationsWithOrders(Instant start, Instant end) {
    return jdbc.sql(LOCATIONS_WITH_ORDERS)
        .param("fromInstant", Timestamp.from(start))
        .param("toInstant", Timestamp.from(end))
        .query(UUID.class)
        .list();
  }

  /**
   * One day's orders of one fulfillment at a location.
   *
   * @param day the local day
   * @param fulfillment pickup, delivery or for here
   * @param currency the orders' currency code
   * @param orders orders that count as sales
   * @param sales what those orders came to
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on that day's orders
   * @param cateringOrders how many of {@code orders} were for catering (KAN-304)
   * @param cateringSales how much of {@code sales} was catering
   */
  public record DayRow(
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

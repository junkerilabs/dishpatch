package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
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
 */
@Repository
public class OrderAnalyticsQueries {

  static final String DAILY =
      """
      SELECT (placed_at AT TIME ZONE :zone)::date AS day,
             fulfillment,
             currency,
             count(*) FILTER (WHERE status <> 'CANCELLED' AND NOT unpaid) AS orders,
             coalesce(sum(total) FILTER (WHERE status <> 'CANCELLED' AND NOT unpaid), 0) AS sales,
             count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled_orders,
             coalesce(sum(total) FILTER (WHERE status = 'CANCELLED'), 0) AS cancelled_amount,
             coalesce(sum(refunded_amount), 0) AS refunded
        FROM (SELECT o.*,
                     (o.payment_method = 'ONLINE'
                      AND o.payment_status IN ('PENDING', 'FAILED')) AS unpaid
                FROM orders o
               WHERE o.tenant_id = :tenantId
                 AND o.location_id = :locationId
                 AND o.placed_at >= :fromInstant
                 AND o.placed_at < :toInstant) AS o
       GROUP BY 1, 2, 3
       ORDER BY 1, 2, 3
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
   * @return a row for each day, fulfillment and currency that had orders, oldest first
   */
  @BoundedResult("two rows a day, one per fulfillment, and callers cap the range at 366 days")
  public List<DayRow> daily(UUID locationId, ZoneId zone, LocalDate from, LocalDate to) {
    Instant start = from.atStartOfDay(zone).toInstant();
    Instant end = to.plusDays(1).atStartOfDay(zone).toInstant();
    return jdbc.sql(DAILY)
        .param("zone", zone.getId())
        .param("locationId", locationId)
        .param("fromInstant", Timestamp.from(start))
        .param("toInstant", Timestamp.from(end))
        .query((rs, row) ->
            new DayRow(
                rs.getObject("day", LocalDate.class),
                Fulfillment.valueOf(rs.getString("fulfillment")),
                rs.getString("currency"),
                rs.getInt("orders"),
                rs.getBigDecimal("sales"),
                rs.getInt("cancelled_orders"),
                rs.getBigDecimal("cancelled_amount"),
                rs.getBigDecimal("refunded")))
        .list();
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
   * @param fulfillment pickup or delivery
   * @param currency the orders' currency code
   * @param orders orders that count as sales
   * @param sales what those orders came to
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on that day's orders
   */
  public record DayRow(
      LocalDate day,
      Fulfillment fulfillment,
      String currency,
      int orders,
      BigDecimal sales,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded) {}
}

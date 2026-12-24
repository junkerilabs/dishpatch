package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/**
 * Sums orders by local weekday and hour, and the items sold (KAN-316). An order counts as a sale by
 * the same rule as {@link OrderAnalyticsQueries}: not cancelled, and paid if paid by card.
 *
 * <p>The statements are standard SQL with bound values, except AT TIME ZONE and ISODOW, which turn
 * each order's time into the location's local hour and weekday; no portable SQL does that.
 *
 * <p>Known shortcut: whether a guest ordered before and when an order was ready are looked up by
 * index for every order in the range. A restaurant with millions of orders a year needs the summary
 * tables of KAN-186 instead.
 */
@Repository
public class SalesReportQueries {

  static final String CELLS =
      """
      SELECT currency,
             weekday,
             hour_of_day,
             fulfillment,
             payment_method,
             SUM(counted) AS orders,
             COALESCE(SUM(CASE WHEN counted = 1 THEN total END), 0) AS sales,
             COALESCE(SUM(CASE WHEN counted = 1 THEN food END), 0) AS food_sales,
             SUM(returning_guest) AS returning_orders,
             SUM(CASE WHEN counted = 1 AND coupon_id IS NOT NULL THEN 1 ELSE 0 END) AS promo_orders,
             SUM(cancelled) AS cancelled_orders,
             COALESCE(SUM(CASE WHEN cancelled = 1 THEN total END), 0) AS cancelled_amount,
             COALESCE(SUM(refunded_amount), 0) AS refunded,
             COUNT(time_to_ready) AS ready_orders,
             COALESCE(SUM(EXTRACT(DAY FROM time_to_ready) * 1440
                          + EXTRACT(HOUR FROM time_to_ready) * 60
                          + EXTRACT(MINUTE FROM time_to_ready)
                          + EXTRACT(SECOND FROM time_to_ready) / 60), 0) AS ready_minutes
        FROM (SELECT o.*,
                     CASE WHEN o.counted = 1 AND o.requested_time IS NULL
                          THEN (SELECT MIN(h.changed_at)
                                  FROM order_status_history h
                                 WHERE h.tenant_id = o.tenant_id
                                   AND h.order_id = o.id
                                   AND h.to_status IN ('READY', 'READY_FOR_PICKUP')) - o.placed_at
                      END AS time_to_ready,
                     CASE WHEN o.counted = 1
                           AND (EXISTS (SELECT 1
                                          FROM orders p
                                         WHERE p.tenant_id = o.tenant_id
                                           AND p.customer_id = o.account_id
                                           AND p.location_id IN (:guestLocationIds)
                                           AND (p.placed_at < o.placed_at
                                                OR (p.placed_at = o.placed_at AND p.id < o.id))
                                           AND p.status <> 'CANCELLED'
                                           AND NOT (p.payment_method = 'ONLINE'
                                                    AND p.payment_status IN ('PENDING', 'FAILED')))
                                OR EXISTS (SELECT 1
                                             FROM orders p
                                            WHERE p.tenant_id = o.tenant_id
                                              AND p.guest_email = o.email
                                              AND p.location_id IN (:guestLocationIds)
                                              AND (p.placed_at < o.placed_at
                                                   OR (p.placed_at = o.placed_at AND p.id < o.id))
                                              AND p.status <> 'CANCELLED'
                                              AND NOT (p.payment_method = 'ONLINE'
                                                       AND p.payment_status
                                                           IN ('PENDING', 'FAILED'))))
                          THEN 1 ELSE 0
                      END AS returning_guest
                FROM (SELECT o.id,
                             o.tenant_id,
                             o.placed_at,
                             o.requested_time,
                             o.currency,
                             o.fulfillment,
                             o.payment_method,
                             o.total,
                             o.subtotal - o.discount AS food,
                             o.refunded_amount,
                             o.coupon_id,
                             u.user_id AS account_id,
                             COALESCE(o.guest_email, u.email) AS email,
                             EXTRACT(ISODOW FROM o.placed_at AT TIME ZONE :zone) AS weekday,
                             EXTRACT(HOUR FROM o.placed_at AT TIME ZONE :zone) AS hour_of_day,
                             CASE WHEN o.status = 'CANCELLED' THEN 1 ELSE 0 END AS cancelled,
                             CASE WHEN o.status <> 'CANCELLED'
                                   AND NOT (o.payment_method = 'ONLINE'
                                            AND o.payment_status IN ('PENDING', 'FAILED'))
                                  THEN 1 ELSE 0 END AS counted
                        FROM orders o
                        LEFT JOIN identity_user_directory u
                          ON u.tenant_id = o.tenant_id
                         AND (u.user_id = o.customer_id
                              OR (o.customer_id IS NULL AND u.email = o.guest_email))
                       WHERE o.tenant_id = :tenantId
                         AND o.location_id IN (:locationIds)
                         AND o.placed_at >= :fromInstant
                         AND o.placed_at < :toInstant) AS o) AS o
       GROUP BY currency, weekday, hour_of_day, fulfillment, payment_method
      """;

  static final String ITEMS =
      """
      SELECT o.currency,
             i.menu_item_id,
             i.item_name,
             MAX(o.placed_at) AS last_sold,
             SUM(i.quantity) AS sold,
             SUM(i.line_total - i.discount_share) AS food_sales
        FROM orders o
        JOIN order_items i
          ON i.tenant_id = o.tenant_id
         AND i.order_id = o.id
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.placed_at >= :fromInstant
         AND o.placed_at < :toInstant
         AND o.status <> 'CANCELLED'
         AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
       GROUP BY o.currency, i.menu_item_id, i.item_name
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the bound tenant
   */
  public SalesReportQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Orders summed by the weekday and hour they were placed.
   *
   * @param window the locations and times
   * @param zone the time zone all of the locations are in
   * @param guestLocationIds where an earlier order makes a guest a returning one
   * @return the sums, in no order
   */
  @BoundedResult("one row per weekday, hour, fulfillment, payment method and currency")
  public List<Cell> cells(Window window, ZoneId zone, Collection<UUID> guestLocationIds) {
    return bind(CELLS, window)
        .param("zone", zone.getId())
        .param("guestLocationIds", guestLocationIds)
        .query((rs, row) ->
            new Cell(
                rs.getString("currency"),
                DayOfWeek.of(rs.getInt("weekday")),
                rs.getInt("hour_of_day"),
                Fulfillment.valueOf(rs.getString("fulfillment")),
                PaymentMethod.valueOf(rs.getString("payment_method")),
                new Sums(
                    rs.getInt("orders"),
                    rs.getBigDecimal("sales"),
                    rs.getBigDecimal("food_sales"),
                    rs.getInt("returning_orders"),
                    rs.getInt("promo_orders"),
                    rs.getInt("cancelled_orders"),
                    rs.getBigDecimal("cancelled_amount"),
                    rs.getBigDecimal("refunded"),
                    rs.getInt("ready_orders"),
                    rs.getBigDecimal("ready_minutes"))))
        .list();
  }

  /**
   * What was sold, per item and the name it had.
   *
   * @param window the locations and times
   * @return the items, in no order
   */
  @BoundedResult("one row per menu item sold and name it had")
  public List<ItemRow> items(Window window) {
    return bind(ITEMS, window)
        .query((rs, row) ->
            new ItemRow(
                rs.getString("currency"),
                rs.getObject("menu_item_id", UUID.class),
                rs.getString("item_name"),
                rs.getTimestamp("last_sold").toInstant(),
                rs.getInt("sold"),
                rs.getBigDecimal("food_sales")))
        .list();
  }

  private StatementSpec bind(String sql, Window window) {
    return jdbc.sql(sql)
        .param("locationIds", window.locationIds())
        .param("fromInstant", Timestamp.from(window.start()))
        .param("toInstant", Timestamp.from(window.end()));
  }

  /**
   * Orders of some locations between two moments.
   *
   * @param locationIds the locations, at least one
   * @param start the first moment
   * @param end the moment after the last
   */
  public record Window(Collection<UUID> locationIds, Instant start, Instant end) {}

  /**
   * The orders placed in one hour of one weekday.
   *
   * @param currency the orders' currency code
   * @param weekday the local weekday
   * @param hour the local hour, from 0
   * @param fulfillment pickup or delivery
   * @param paymentMethod how they were paid
   * @param sums what they came to
   */
  public record Cell(
      String currency,
      DayOfWeek weekday,
      int hour,
      Fulfillment fulfillment,
      PaymentMethod paymentMethod,
      Sums sums) {}

  /**
   * What some orders came to.
   *
   * @param orders orders that count as sales
   * @param sales their totals
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param returningOrders how many came from a guest who had ordered before
   * @param promoOrders how many used a promo code
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on any of the orders
   * @param readyOrders how many orders for right away were made ready
   * @param readyMinutes the minutes those took from being placed, added up
   */
  public record Sums(
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      int returningOrders,
      int promoOrders,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      int readyOrders,
      BigDecimal readyMinutes) {

    /** No orders. */
    public static final Sums NONE =
        new Sums(
            0,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            0,
            0,
            0,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            0,
            BigDecimal.ZERO);

    /**
     * These orders and more.
     *
     * @param more the others
     * @return both together
     */
    public Sums plus(Sums more) {
      return new Sums(
          orders + more.orders,
          sales.add(more.sales),
          foodSales.add(more.foodSales),
          returningOrders + more.returningOrders,
          promoOrders + more.promoOrders,
          cancelledOrders + more.cancelledOrders,
          cancelledAmount.add(more.cancelledAmount),
          refunded.add(more.refunded),
          readyOrders + more.readyOrders,
          readyMinutes.add(more.readyMinutes));
    }
  }

  /**
   * What was sold of one menu item under one name.
   *
   * @param currency the orders' currency code
   * @param menuItemId the item
   * @param name the name on the orders
   * @param lastSold when it was last ordered under that name
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   */
  public record ItemRow(
      String currency,
      UUID menuItemId,
      String name,
      Instant lastSold,
      int sold,
      BigDecimal foodSales) {}
}

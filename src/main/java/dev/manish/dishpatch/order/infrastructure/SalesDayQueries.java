package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries.DayRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Cell;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.ItemRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Sums;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Keeps and reads the daily sales summaries (KAN-186): for each location and day, what every hour
 * came to and what was sold. A day whose row in {@code sales_days} is stale, missing or cut in
 * another time zone is not used; its figures come from the orders instead.
 */
@Repository
public class SalesDayQueries {

  // The location is read from locations, so a location of another tenant, or none, gives no row.
  // The row stays locked to the end of the transaction, so a change to one of the day's orders and
  // adding the day up never pass each other unseen.
  static final String LOCK_AS_STALE =
      """
      INSERT INTO sales_days AS d (id, tenant_id, location_id, day, time_zone, stale)
      SELECT :id, l.tenant_id, l.id, :day, :zone, true
        FROM locations l
       WHERE l.tenant_id = :tenantId AND l.id = :locationId
      ON CONFLICT (tenant_id, location_id, day) DO UPDATE SET stale = true
      """;

  static final String FINISH =
      """
      UPDATE sales_days SET stale = false, time_zone = :zone
       WHERE tenant_id = :tenantId AND location_id = :locationId AND day = :day
      """;

  static final String CLEAR_HOURS =
      """
      DELETE FROM sales_day_hours
       WHERE tenant_id = :tenantId AND location_id = :locationId AND day = :day
      """;

  static final String CLEAR_ITEMS =
      """
      DELETE FROM sales_day_items
       WHERE tenant_id = :tenantId AND location_id = :locationId AND day = :day
      """;

  static final String ADD_HOUR =
      """
      INSERT INTO sales_day_hours
             (id, tenant_id, location_id, day, hour_of_day, fulfillment, payment_method, currency,
              orders, sales, food_sales, discount, loyalty_discount, promo_orders,
              cancelled_orders, cancelled_amount, refunded, catering_orders, catering_sales,
              ready_orders, ready_seconds, channel)
      SELECT :id, d.tenant_id, d.location_id, d.day, :hour, :fulfillment, :paymentMethod, :currency,
             :orders, :sales, :foodSales, :discount, :loyaltyDiscount, :promoOrders,
             :cancelledOrders, :cancelledAmount, :refunded, :cateringOrders, :cateringSales,
             :readyOrders, :readySeconds, :channel
        FROM sales_days d
       WHERE d.tenant_id = :tenantId AND d.location_id = :locationId AND d.day = :day
      """;

  static final String ADD_ITEM =
      """
      INSERT INTO sales_day_items
             (id, tenant_id, location_id, day, currency, menu_item_id, item_name, last_sold, sold,
              food_sales)
      SELECT :id, d.tenant_id, d.location_id, d.day, :currency, :menuItemId, :itemName, :lastSold,
             :sold, :foodSales
        FROM sales_days d
       WHERE d.tenant_id = :tenantId AND d.location_id = :locationId AND d.day = :day
      """;

  static final String READY_DAYS =
      """
      SELECT day
        FROM sales_days
       WHERE tenant_id = :tenantId
         AND location_id IN (:locationIds)
         AND day BETWEEN :from AND :to
         AND time_zone = :zone
         AND stale = false
       GROUP BY day
      HAVING COUNT(*) = :locations
       ORDER BY day
      """;

  static final String DAILY =
      """
      SELECT day,
             fulfillment,
             currency,
             SUM(orders) AS orders,
             SUM(sales) AS sales,
             SUM(food_sales) AS food_sales,
             SUM(cancelled_orders) AS cancelled_orders,
             SUM(cancelled_amount) AS cancelled_amount,
             SUM(refunded) AS refunded,
             SUM(catering_orders) AS catering_orders,
             SUM(catering_sales) AS catering_sales
        FROM sales_day_hours
       WHERE tenant_id = :tenantId AND location_id = :locationId AND day IN (:days)
         AND channel IN (:channels) AND payment_method IN (:paymentMethods)
       GROUP BY day, fulfillment, currency
       ORDER BY day, fulfillment, currency
      """;

  static final String CELLS =
      """
      SELECT currency,
             EXTRACT(ISODOW FROM day) AS weekday,
             hour_of_day,
             fulfillment,
             payment_method,
             channel,
             SUM(orders) AS orders,
             SUM(sales) AS sales,
             SUM(food_sales) AS food_sales,
             SUM(discount) AS discount,
             SUM(loyalty_discount) AS loyalty_discount,
             SUM(promo_orders) AS promo_orders,
             SUM(cancelled_orders) AS cancelled_orders,
             SUM(cancelled_amount) AS cancelled_amount,
             SUM(refunded) AS refunded,
             SUM(catering_orders) AS catering_orders,
             SUM(catering_sales) AS catering_sales,
             SUM(ready_orders) AS ready_orders,
             SUM(ready_seconds) AS ready_seconds
        FROM sales_day_hours
       WHERE tenant_id = :tenantId AND location_id IN (:locationIds) AND day IN (:days)
         AND channel IN (:channels) AND payment_method IN (:paymentMethods)
       GROUP BY currency, EXTRACT(ISODOW FROM day), hour_of_day, fulfillment, payment_method,
                channel
      """;

  static final String ITEMS =
      """
      SELECT currency,
             menu_item_id,
             item_name,
             MAX(last_sold) AS last_sold,
             SUM(sold) AS sold,
             SUM(food_sales) AS food_sales
        FROM sales_day_items
       WHERE tenant_id = :tenantId AND location_id IN (:locationIds) AND day IN (:days)
       GROUP BY currency, menu_item_id, item_name
      """;

  static final String FIRST_ORDERS =
      """
      SELECT location_id, MIN(placed_at) AS first_order
        FROM orders
       WHERE tenant_id = :tenantId
       GROUP BY location_id
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the bound tenant
   */
  public SalesDayQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Marks a day as stale and locks it until the transaction ends, so its figures come from the
   * orders until {@link #replace} has added it up again.
   *
   * @param locationId the location
   * @param zone the zone its days are cut in
   * @param day the local day
   */
  public void lockAsStale(UUID locationId, ZoneId zone, LocalDate day) {
    jdbc.sql(LOCK_AS_STALE)
        .param("id", UUID.randomUUID())
        .param("locationId", locationId)
        .param("day", day)
        .param("zone", zone.getId())
        .update();
  }

  /**
   * Writes a day's figures over the ones it had, and makes the day usable. Call {@link
   * #lockAsStale} first, in the same transaction and before reading the figures.
   *
   * @param locationId the location
   * @param zone the zone the day was cut in
   * @param day the local day
   * @param hours what each hour of it came to
   * @param items what was sold on it
   */
  public void replace(
      UUID locationId, ZoneId zone, LocalDate day, List<Cell> hours, List<ItemRow> items) {
    for (String clear : List.of(CLEAR_HOURS, CLEAR_ITEMS)) {
      jdbc.sql(clear).param("locationId", locationId).param("day", day).update();
    }
    jdbc.batchUpdate(ADD_HOUR, hours.stream().map(cell -> hour(locationId, day, cell)).toList());
    jdbc.batchUpdate(ADD_ITEM, items.stream().map(item -> item(locationId, day, item)).toList());
    jdbc.sql(FINISH)
        .param("locationId", locationId)
        .param("day", day)
        .param("zone", zone.getId())
        .update();
  }

  private static Map<String, Object> hour(UUID locationId, LocalDate day, Cell cell) {
    Sums sums = cell.sums();
    Map<String, Object> row = new HashMap<>();
    row.put("id", UUID.randomUUID());
    row.put("locationId", locationId);
    row.put("day", day);
    row.put("hour", cell.hour());
    row.put("fulfillment", cell.fulfillment().name());
    row.put("paymentMethod", cell.paymentMethod().name());
    row.put("channel", cell.channel().name());
    row.put("currency", cell.currency());
    row.put("orders", sums.orders());
    row.put("sales", sums.sales());
    row.put("foodSales", sums.foodSales());
    row.put("discount", sums.discount());
    row.put("loyaltyDiscount", sums.loyaltyDiscount());
    row.put("promoOrders", sums.promoOrders());
    row.put("cancelledOrders", sums.cancelledOrders());
    row.put("cancelledAmount", sums.cancelledAmount());
    row.put("refunded", sums.refunded());
    row.put("cateringOrders", sums.cateringOrders());
    row.put("cateringSales", sums.cateringSales());
    row.put("readyOrders", sums.readyOrders());
    row.put("readySeconds", sums.readySeconds());
    return row;
  }

  private static Map<String, Object> item(UUID locationId, LocalDate day, ItemRow item) {
    // An item that staff named themselves has no menu item, which Map.of would refuse.
    Map<String, Object> row = new HashMap<>();
    row.put("id", UUID.randomUUID());
    row.put("locationId", locationId);
    row.put("day", day);
    row.put("currency", item.currency());
    row.put("menuItemId", item.menuItemId());
    row.put("itemName", item.name());
    row.put("lastSold", Timestamp.from(item.lastSold()));
    row.put("sold", item.sold());
    row.put("foodSales", item.foodSales());
    return row;
  }

  /**
   * The days whose summaries can be used for all of some locations.
   *
   * @param locationIds the locations, at least one
   * @param zone the zone their days are cut in now
   * @param from the first day
   * @param to the last day
   * @return the days, oldest first
   */
  @BoundedResult("one row per day, and callers cap the range")
  public List<LocalDate> readyDays(
      Collection<UUID> locationIds, ZoneId zone, LocalDate from, LocalDate to) {
    return jdbc.sql(READY_DAYS)
        .param("locationIds", locationIds)
        .param("locations", locationIds.size())
        .param("from", from)
        .param("to", to)
        .param("zone", zone.getId())
        .query(LocalDate.class)
        .list();
  }

  /**
   * One location's orders on some days, as {@link OrderAnalyticsQueries#daily} adds them up.
   *
   * @param locationId the location
   * @param days days from {@link #readyDays}, at least one
   * @param filter which orders
   * @return a row for each day, fulfillment and currency that had orders, oldest first
   */
  @BoundedResult("three rows a day, one per fulfillment, and callers cap the range at 366 days")
  public List<DayRow> daily(UUID locationId, Collection<LocalDate> days, SalesFilter filter) {
    return SalesReportQueries.filtered(jdbc.sql(DAILY), filter)
        .param("locationId", locationId)
        .param("days", days)
        .query((rs, row) -> OrderAnalyticsQueries.day(rs))
        .list();
  }

  /**
   * Orders on some days by weekday and hour, as {@link SalesReportQueries#cells} adds them up.
   *
   * @param locationIds the locations
   * @param days days from {@link #readyDays}, at least one
   * @param filter which orders
   * @return the sums, in no order
   */
  @BoundedResult("one row per weekday, hour, fulfillment, payment method, channel, currency")
  public List<Cell> cells(
      Collection<UUID> locationIds, Collection<LocalDate> days, SalesFilter filter) {
    return SalesReportQueries.filtered(jdbc.sql(CELLS), filter)
        .param("locationIds", locationIds)
        .param("days", days)
        .query((rs, row) -> SalesReportQueries.cell(rs))
        .list();
  }

  /**
   * What was sold on some days, in every order, as {@link SalesReportQueries#items} adds it up.
   *
   * @param locationIds the locations
   * @param days days from {@link #readyDays}, at least one
   * @return the items, in no order
   */
  @BoundedResult("one row per menu item sold and name it had")
  public List<ItemRow> items(Collection<UUID> locationIds, Collection<LocalDate> days) {
    return jdbc.sql(ITEMS)
        .param("locationIds", locationIds)
        .param("days", days)
        .query((rs, row) -> SalesReportQueries.item(rs))
        .list();
  }

  /**
   * When each location had its first order.
   *
   * @return the time, by location
   */
  @BoundedResult("one row per location of the restaurant")
  public Map<UUID, Instant> firstOrders() {
    Map<UUID, Instant> firsts = new HashMap<>();
    jdbc.sql(FIRST_ORDERS)
        .query((rs, row) ->
            Map.entry(
                rs.getObject("location_id", UUID.class),
                rs.getTimestamp("first_order").toInstant()))
        .list()
        .forEach(entry -> firsts.put(entry.getKey(), entry.getValue()));
    return firsts;
  }
}

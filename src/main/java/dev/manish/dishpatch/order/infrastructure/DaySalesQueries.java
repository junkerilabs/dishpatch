package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/**
 * Sums one day of a location's orders for its tills (KAN-496), straight from the orders by the
 * location's index. What counts is as in {@link SalesReportQueries}: not cancelled, and paid if
 * paid by card.
 */
@Repository
public class DaySalesQueries {

  private static final String COUNTED =
      """
      o.status <> 'CANCELLED'
      AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
      """;

  private static final String IN_DAY =
      """
          o.tenant_id = :tenantId
      AND o.location_id = :locationId
      AND o.currency = :currency
      AND o.placed_at >= :fromInstant
      AND o.placed_at < :toInstant
      AND (:everyone = TRUE OR o.taken_by = :person)
      """;

  static final String PARTS =
      """
      SELECT taken_by,
             channel,
             payment_method,
             custom_tender_name,
             SUM(counted) AS orders,
             COALESCE(SUM(CASE WHEN counted = 1 THEN total END), 0) AS sales,
             COALESCE(SUM(CASE WHEN counted = 1 THEN subtotal - discount END), 0) AS food_sales,
             COALESCE(SUM(refunded_amount), 0) AS refunded,
             COALESCE(SUM(CASE WHEN counted = 1 AND payment_status <> 'REFUNDED' THEN tip END), 0)
                 AS tips
        FROM (SELECT o.*, CASE WHEN %s THEN 1 ELSE 0 END AS counted
                FROM orders o
               WHERE %s) AS o
       GROUP BY taken_by, channel, payment_method, custom_tender_name
      """
          .formatted(COUNTED, IN_DAY);

  static final String DISHES =
      """
      SELECT i.menu_item_id,
             CASE WHEN i.menu_item_id IS NULL THEN i.item_name END AS own_name,
             (array_agg(i.item_name ORDER BY o.placed_at DESC, i.id))[1] AS name,
             SUM(i.quantity) AS sold,
             SUM(i.line_total - i.discount_share) AS food_sales
        FROM orders o
        JOIN order_items i
          ON i.tenant_id = o.tenant_id
         AND i.order_id = o.id
         AND coalesce(i.change, '') <> 'REMOVED'
       WHERE %s
         AND %s
       GROUP BY i.menu_item_id, own_name
       ORDER BY sold DESC, food_sales DESC, name
      """
          .formatted(COUNTED, IN_DAY);

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the bound tenant
   */
  public DaySalesQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The orders, summed by who took them, where they came from and how they were paid.
   *
   * @param scope which orders
   * @return the sums, in no particular order
   */
  @BoundedResult("one row per staff member, channel and way to pay of one location's day")
  public List<PartRow> parts(Scope scope) {
    return in(PARTS, scope)
        .query((row, number) ->
            new PartRow(
                Optional.ofNullable(row.getObject("taken_by", UUID.class)),
                OrderChannel.valueOf(row.getString("channel")),
                row.getString("payment_method"),
                Optional.ofNullable(row.getString("custom_tender_name")),
                row.getInt("orders"),
                row.getBigDecimal("sales"),
                row.getBigDecimal("food_sales"),
                row.getBigDecimal("refunded"),
                row.getBigDecimal("tips")))
        .list();
  }

  /**
   * The dishes sold.
   *
   * @param scope which orders
   * @return the dishes, the most sold first
   */
  @BoundedResult("one row per dish of one location's menu, and per item staff named that day")
  public List<DishRow> dishes(Scope scope) {
    return in(DISHES, scope)
        .query((row, number) ->
            new DishRow(
                Optional.ofNullable(row.getObject("menu_item_id", UUID.class)),
                row.getString("name"),
                row.getInt("sold"),
                row.getBigDecimal("food_sales")))
        .list();
  }

  private StatementSpec in(String sql, Scope scope) {
    return jdbc.sql(sql)
        .param("locationId", scope.locationId())
        .param("currency", scope.currency())
        .param("fromInstant", Timestamp.from(scope.from()))
        .param("toInstant", Timestamp.from(scope.to()))
        .param("everyone", scope.person() == null)
        .param("person", scope.person() == null ? scope.locationId() : scope.person());
  }

  /**
   * Which orders to add up.
   *
   * @param locationId the location
   * @param currency the currency it sells in
   * @param from orders placed from here
   * @param to and before here
   * @param person only those this staff member took, or null for every order
   */
  public record Scope(
      UUID locationId, String currency, Instant from, Instant to, @Nullable UUID person) {}

  /**
   * Orders that one person took, from one place, paid one way.
   *
   * @param takenBy who took them, or empty for nobody
   * @param channel where they came from
   * @param paymentMethod how they were paid
   * @param customTender the location's own way to pay
   * @param orders how many count as sales
   * @param sales their totals
   * @param foodSales their food and drink after discounts
   * @param refunded what was given back
   * @param tips the tips on those that are not refunded altogether
   */
  public record PartRow(
      Optional<UUID> takenBy,
      OrderChannel channel,
      String paymentMethod,
      Optional<String> customTender,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal refunded,
      BigDecimal tips) {}

  /**
   * A dish.
   *
   * @param itemId the menu item, or empty for one that staff named
   * @param name its newest name
   * @param sold how many
   * @param foodSales what they came to after discounts
   */
  public record DishRow(Optional<UUID> itemId, String name, int sold, BigDecimal foodSales) {}
}

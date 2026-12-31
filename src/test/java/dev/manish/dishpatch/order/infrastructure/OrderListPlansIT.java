package dev.manish.dishpatch.order.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checks that each shape of the order list (KAN-97), and the analytics (KAN-212, KAN-316), can be
 * read from an index, so a page or report stays fast however many orders a restaurant has.
 * Sequential scans are switched off for the check, so the planner shows which index serves the
 * query. Each check first adds a busy restaurant's orders and gathers statistics, so the plan does
 * not depend on what other tests left in the table.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class OrderListPlansIT {

  private static final String LIST =
      """
      EXPLAIN SELECT o.id FROM orders o WHERE o.tenant_id = '%s' %s
       ORDER BY o.placed_at DESC, o.id DESC LIMIT 21
      """;

  @Autowired private Flyway flyway;

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "every location | | ix_orders_tenant_id_placed_at_id",
        "one location | AND o.location_id = '%s' | ix_orders_tenant_id_location_id_placed_at_id",
        "a customer | AND o.customer_id = '%s' | ix_orders_tenant_id_customer_id_placed_at_id",
        "a later page | AND o.location_id = '%s' AND o.placed_at < '2027-01-05T00:00:00Z'"
            + " | ix_orders_tenant_id_location_id_placed_at_id"
      })
  void eachListShape_readsFromItsIndex(String shape, String filter, String index) {
    // On a table holding a row or two, whatever other tests left behind, the planner may take
    // any of the indexes; with a busy restaurant's orders and fresh statistics it takes the one
    // a real restaurant gets.
    List<String> plan =
        asBusyRestaurant((sql, tenant, location) -> {
          String where =
              filter == null
                  ? ""
                  : filter.formatted(shape.equals("a customer") ? UUID.randomUUID() : location);
          return sql.queryForList(LIST.formatted(tenant, where), String.class);
        });

    assertThat(String.join("\n", plan)).as(shape).contains(index);
  }

  @Test
  void upcomingOrders_readFromTheirOwnIndex() {
    List<String> plan =
        asBusyRestaurant((sql, tenant, location) -> {
          // One order in fifty is for a later time.
          sql.update(
              """
              UPDATE orders
                 SET requested_time = placed_at + interval '2 days',
                     kitchen_at = placed_at + interval '47 hours'
               WHERE tenant_id = ? AND mod(cast(substr(order_number, 4) AS integer), 50) = 0
              """,
              tenant);
          sql.execute("ANALYZE orders");
          return sql.queryForList(
              """
              EXPLAIN SELECT o.id FROM orders o
               WHERE o.tenant_id = '%s' AND o.requested_time IS NOT NULL
                 AND o.status IN ('PENDING', 'CONFIRMED')
                 AND (o.requested_time > '1970-01-01T00:00:00Z'
                   OR (o.requested_time = '1970-01-01T00:00:00Z' AND o.id > '%s'))
               ORDER BY o.requested_time, o.id LIMIT 21
              """
                  .formatted(tenant, new UUID(0, 0)),
              String.class);
        });

    assertThat(String.join("\n", plan)).contains("ix_orders_tenant_id_requested_time");
  }

  @Test
  void cateringOrdersOfOneDay_areCountedFromTheirOwnIndex() {
    // The count runs while other catering orders at the location wait (KAN-304).
    List<String> plan =
        asBusyRestaurant((sql, tenant, location) -> {
          sql.update(
              """
              UPDATE orders
                 SET requested_time = placed_at + interval '2 days',
                     catering_date = cast(placed_at + interval '2 days' AS date)
               WHERE tenant_id = ? AND mod(cast(substr(order_number, 4) AS integer), 50) = 0
              """,
              tenant);
          sql.execute("ANALYZE orders");
          return sql.queryForList(
              """
              EXPLAIN SELECT count(*) FROM orders o
               WHERE o.tenant_id = '%s' AND o.location_id = '%s'
                 AND o.catering_date = '2027-01-05' AND o.status <> 'CANCELLED'
              """
                  .formatted(tenant, location),
              String.class);
        });

    assertThat(String.join("\n", plan)).contains("ix_orders_tenant_id_location_id_catering_date");
  }

  /**
   * The analytics queries have no order to match an index by, so on an empty table every index
   * costs the same and the planner's pick says nothing. This check fills a rolled-back transaction
   * with a restaurant's orders and gathers statistics, as the schema owner because only the owner
   * may analyze, so the plan is the one a busy restaurant gets.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "one location's days | DAILY | ix_orders_tenant_id_location_id_placed_at_id",
        "an owner's locations | LOCATIONS_WITH_ORDERS | ix_orders_tenant_id_placed_at_id",
        "sales by hour | CELLS | ix_orders_tenant_id_location_id_placed_at_id",
        "returning guests | RETURNING | ix_orders_tenant_id_customer_id_placed_at_id",
        "tax | TAX | ix_orders_tenant_id_location_id_placed_at_id",
        "own ways to pay | CUSTOM_TENDERS | ix_orders_tenant_id_location_id_placed_at_id",
        "best sellers | ITEMS | ix_orders_tenant_id_location_id_placed_at_id"
      })
  void analytics_readFromTheOrdersByTimeIndexes(String shape, String query, String index) {
    String named =
        switch (query) {
          case "DAILY" -> OrderAnalyticsQueries.DAILY;
          case "CELLS" -> SalesReportQueries.CELLS;
          case "RETURNING" -> SalesReportQueries.RETURNING;
          case "TAX" -> SalesReportQueries.TAX;
          case "CUSTOM_TENDERS" -> SalesReportQueries.CUSTOM_TENDERS;
          case "ITEMS" -> SalesReportQueries.ITEMS;
          default -> OrderAnalyticsQueries.LOCATIONS_WITH_ORDERS;
        };
    List<String> plan =
        asBusyRestaurant((sql, tenant, location) ->
            sql.queryForList(
                "EXPLAIN %s"
                    .formatted(named)
                    .replace(":zone", "'America/New_York'")
                    .replace(":tenantId", "'%s'".formatted(tenant))
                    .replace(":locationIds", "'%s'".formatted(location))
                    .replace(":guestLocationIds", "'%s'".formatted(location))
                    .replace(":locationId", "'%s'".formatted(location))
                    .replace(":fromInstant", "'2027-03-01T05:00:00Z'")
                    .replace(":toInstant", "'2027-04-01T04:00:00Z'")
                    .replace(":channels", "'WEBSITE', 'TILL', 'APP'")
                    .replace(":deliveryServices", "'GRUBHUB', 'DOORDASH', 'UBER_EATS'")
                    .replace(
                        ":paymentMethods",
                        "'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL'"),
                String.class));

    assertThat(String.join("\n", plan)).as(shape).contains(index);
  }

  /** Reads a plan for a busy restaurant's orders, in a transaction that is rolled back. */
  private List<String> asBusyRestaurant(PlanQuery query) {
    DataSource owner = flyway.getConfiguration().getDataSource();
    return new TransactionTemplate(new DataSourceTransactionManager(owner))
        .execute(status -> {
          status.setRollbackOnly();
          JdbcTemplate sql = new JdbcTemplate(owner);
          UUID tenant = UUID.randomUUID();
          UUID location = saveBusyRestaurant(sql, tenant);
          sql.execute("ANALYZE orders, order_items");
          sql.execute("SET LOCAL enable_seqscan = off");
          return query.plan(sql, tenant, location);
        });
  }

  @FunctionalInterface
  private interface PlanQuery {
    List<String> plan(JdbcTemplate sql, UUID tenant, UUID location);
  }

  /**
   * Saves a restaurant with eight locations and a thousand orders of one line each; returns one
   * location.
   */
  private static UUID saveBusyRestaurant(JdbcTemplate sql, UUID tenant) {
    sql.update(
        "INSERT INTO tenants (id, slug, name) VALUES (?, ?, 'Plans')",
        tenant,
        "plans-%s".formatted(TestData.hex(8)));
    sql.update(
        """
        INSERT INTO locations (id, tenant_id, slug, name, address_line1, city, region,
                               postal_code, country_code, phone, time_zone, currency, order_prefix)
        SELECT gen_random_uuid(), ?, format('loc-%s', n), 'Main', '1 Main St', 'New York', 'NY',
               '10001', 'US', '+12125550123', 'America/New_York', 'USD', 'MS-'
          FROM generate_series(1, 8) AS n
        """,
        tenant);
    sql.update(
        """
        INSERT INTO orders (id, tenant_id, location_id, order_number, guest_name, guest_email,
                            guest_phone, fulfillment, payment_method, currency, tax_rate,
                            subtotal, tax, total, placed_at)
        SELECT gen_random_uuid(), l.tenant_id, l.id, format('MS-%s', n), 'Ana',
               'ana@example.com', '+12125550123', 'PICKUP', 'CASH_ON_PICKUP', 'USD', 0,
               10, 0, 10, timestamptz '2027-01-01 00:00Z' + n * interval '13 minutes'
          FROM locations l, generate_series(1, 1000) AS n
         WHERE l.tenant_id = ?
        """,
        tenant);
    saveOrderLines(sql, tenant);
    return sql.queryForObject(
        "SELECT id FROM locations WHERE tenant_id = ? ORDER BY slug LIMIT 1", UUID.class, tenant);
  }

  /** Gives each order a line, so the planner doesn't take the lines for an almost empty table. */
  private static void saveOrderLines(JdbcTemplate sql, UUID tenant) {
    UUID category = UUID.randomUUID();
    sql.update(
        "INSERT INTO menu_categories (id, tenant_id, name, sort_order) VALUES (?, ?, 'Momo', 0)",
        category,
        tenant);
    UUID item = UUID.randomUUID();
    sql.update(
        """
        INSERT INTO menu_items (id, tenant_id, category_id, name, price, sort_order)
        VALUES (?, ?, ?, 'Momo', 10, 0)
        """,
        item,
        tenant,
        category);
    sql.update(
        """
        INSERT INTO order_items (id, tenant_id, order_id, line_number, menu_item_id, item_name,
                                 item_price, unit_price, quantity, line_total)
        SELECT gen_random_uuid(), o.tenant_id, o.id, 1, ?, 'Momo', 10, 10, 1, 10
          FROM orders o
         WHERE o.tenant_id = ?
        """,
        item,
        tenant);
  }
}

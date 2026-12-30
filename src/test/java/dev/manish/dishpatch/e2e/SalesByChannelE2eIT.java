package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.application.SalesDays;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The sales reports split by where orders were placed and how they were paid (KAN-379), from the
 * orders and from the daily summaries alike.
 */
class SalesByChannelE2eIT extends TillE2eTest {

  private static final String REPORT = "/api/v1/orders/analytics/summary?from=%s&to=%s%s";
  private static final String DAYS = "/api/v1/orders/analytics?from=%s&to=%s%s";
  private static final String DAY = "2026-03-14";
  private static final Instant NOON = Instant.parse("2026-03-14T16:00:00Z");

  @Autowired private OrderRepository orders;
  @Autowired private SalesDays salesDays;

  @Test
  void channelsAddUpToTheTotals_andFiltersLeaveTheRestOut() {
    openDrawer(cashier, "0");
    String refunded = takeOrder(cashier);
    payCash(cashier, refunded, TWO_COLAS).expectStatus().isCreated();
    refundCash(manager, refunded, "2.00").expectStatus().isCreated();
    payCash(cashier, takeOrder(cashier), TWO_COLAS).expectStatus().isCreated();
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    TwoTenants.as(
        tenant,
        () ->
            orders.save(
                Order.place(
                    OrderFixtures.customerDelivery(
                        location, customer, menu.colaId(), TestData.hex(8)))));
    schemaOwner
        .jdbc()
        .sql("update orders set placed_at = :at where tenant_id = :tenantId")
        .param("at", Timestamp.from(NOON))
        .param("tenantId", tenant.getId())
        .update();

    check();
    // The day is over, so its summary is what is read from here on.
    TwoTenants.as(
        tenant,
        () -> {
          salesDays.repair();
          return null;
        });
    assertThat(hours("channel = 'TILL' and orders = 2 and refunded = 2")).isEqualTo(1);
    check();
  }

  /** What V615 and a release that still runs beside it leave behind. */
  @Test
  void hoursAddedUpWithoutChannel_areTheWebsites() {
    UUID day = UUID.randomUUID();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into sales_days (id, tenant_id, location_id, day, time_zone, stale)
            values (:id, :tenantId, :locationId, '2026-03-14', 'America/New_York', false)
            """)
        .param("id", day)
        .param("tenantId", tenant.getId())
        .param("locationId", location)
        .update();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into sales_day_hours
                   (id, tenant_id, location_id, day, hour_of_day, fulfillment, payment_method,
                    currency, orders, sales, food_sales, discount, loyalty_discount, promo_orders,
                    cancelled_orders, cancelled_amount, refunded, catering_orders, catering_sales,
                    ready_orders, ready_seconds)
            values (:id, :tenantId, :locationId, '2026-03-14', 12, 'PICKUP', 'ONLINE',
                    'USD', 3, 30, 25, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            """)
        .param("id", day)
        .param("tenantId", tenant.getId())
        .param("locationId", location)
        .update();

    JsonNode channels = usd("&locationId=%s".formatted(location)).get("byChannel");

    assertThat(channels).hasSize(1);
    assertThat(channels.get(0).get("channel").asString()).isEqualTo("WEBSITE");
    assertThat(channels.get(0).get("orders").asInt()).isEqualTo(3);
  }

  @Test
  void unknownFilters_areRefused() {
    for (String filter : List.of("&channel=PHONE", "&paymentMethod=CHEQUE")) {
      owner.get(REPORT.formatted(DAY, DAY, filter)).expectStatus().isBadRequest();
      owner.get(DAYS.formatted(DAY, DAY, filter)).expectStatus().isBadRequest();
    }
  }

  private void check() {
    JsonNode everything = usd("");
    JsonNode totals = everything.get("totals");
    assertThat(totals.get("orders").asInt()).isEqualTo(3);
    // The two orders at the till name nobody, so they are neither new guests nor returning ones.
    assertThat(totals.get("newGuests").asInt()).isEqualTo(1);
    JsonNode channels = everything.get("byChannel");
    assertThat(channels.valueStream().map(row -> row.get("channel").asString()))
        .containsExactly("WEBSITE", "TILL");
    for (String split : List.of("byChannel", "byPaymentMethod")) {
      for (String figure : List.of("orders", "sales", "foodSales", "refunded")) {
        assertThat(sum(everything.get(split), figure))
            .as("%s %s", split, figure)
            .isEqualByComparingTo(amount(totals, figure));
      }
    }

    JsonNode atTheTill = usd("&channel=TILL");
    assertSame(atTheTill.get("totals"), channels.get(1));
    assertAmount(atTheTill.get("totals"), "sales", "12.80");
    assertAmount(atTheTill.get("totals"), "tax", "0.80");
    assertAmount(atTheTill.get("totals"), "refunded", "2.00");
    assertThat(atTheTill.get("topByQuantity").get(0).get("sold").asInt()).isEqualTo(4);
    assertSame(usd("&channel=WEBSITE").get("totals"), channels.get(0));

    JsonNode cash = usd("&paymentMethod=CASH_AT_TILL");
    assertThat(cash.get("totals").get("orders").asInt()).isEqualTo(2);
    JsonNode anyCash =
        usd("&paymentMethod=CASH_AT_TILL&paymentMethod=CASH_ON_DELIVERY&paymentMethod=ONLINE");
    assertThat(anyCash.get("totals").get("orders").asInt()).isEqualTo(3);
    assertThat(days("&channel=APP")).isEmpty();
    assertThat(days("&channel=TILL")).hasSize(1);
    assertThat(days("&channel=TILL").get(0).get("orders").asInt()).isEqualTo(2);
    assertThat(days("&paymentMethod=CASH_ON_DELIVERY").get(0).get("fulfillment").asString())
        .isEqualTo("DELIVERY");
    assertThat(days("")).hasSize(2);
  }

  private static void assertSame(JsonNode totals, JsonNode part) {
    for (String figure : List.of("orders", "sales", "foodSales", "averageOrder", "refunded")) {
      assertAmount(totals, figure, amount(part, figure).toPlainString());
    }
  }

  private static void assertAmount(JsonNode part, String figure, String expected) {
    assertThat(amount(part, figure)).as(figure).isEqualByComparingTo(expected);
  }

  private static BigDecimal amount(JsonNode part, String figure) {
    return new BigDecimal(part.get(figure).asString());
  }

  private static BigDecimal sum(JsonNode rows, String figure) {
    return rows.valueStream()
        .map(row -> amount(row, figure))
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private JsonNode usd(String filter) {
    return read(owner, REPORT.formatted(DAY, DAY, filter)).get("currencies").get(0);
  }

  private JsonNode days(String filter) {
    return read(owner, DAYS.formatted(DAY, DAY, filter)).get("days");
  }

  private long hours(String which) {
    return schemaOwner
        .jdbc()
        .sql(
            "select count(*) from sales_day_hours where tenant_id = :tenantId and %s"
                .formatted(which))
        .param("tenantId", tenant.getId())
        .query(Long.class)
        .single();
  }
}

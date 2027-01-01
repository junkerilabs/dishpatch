package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The day's sales on the till, by person, way to pay and dish (KAN-496). */
class DaySalesE2eIT extends TillE2eTest {

  // Made up, and another one than the manager's.
  private static final String OWNER_PIN = new StringBuilder(MANAGER_PIN).reverse().toString();

  @Test
  void manager_seesEveryonesDay_asTheSalesReportHasIt() {
    sellTheDay();

    JsonNode day = read(manager, path());

    assertThat(day.get("date").asString()).isEqualTo(today().toString());
    assertThat(day.has("person")).isFalse();
    // 6.40 in cash by the cashier, 16.20 not paid yet by the manager. The cancelled one is gone.
    assertThat(day.get("total").get("orders").asInt()).isEqualTo(2);
    assertThat(day.get("total").get("sales").asString()).isEqualTo("22.60");
    assertThat(day.get("total").get("refunded").asString()).isEqualTo("1.40");
    assertThat(day.get("sellers").valueStream().map(who -> who.get("personId").asString()))
        .containsExactly(managerId.toString(), staffId.toString());
    assertThat(day.get("sellers").get(1).get("part").get("sales").asString()).isEqualTo("6.40");
    assertThat(day.get("payments").valueStream().map(way -> way.get("paymentMethod").asString()))
        .containsExactly("CASH_ON_PICKUP", "CASH_AT_TILL");
    assertThat(day.get("dishes").valueStream().map(dish -> dish.get("name").asString()))
        .containsExactly("Cola", "Burger", "Bag");
    assertThat(day.get("dishes").get(0).get("sold").asInt()).isEqualTo(3);

    JsonNode report =
        read(
                owner,
                "/api/v1/orders/analytics/summary?from=%1$s&to=%1$s&locationId=%2$s"
                    .formatted(today(), location))
            .get("currencies")
            .get(0);
    for (String figure : List.of("orders", "sales", "foodSales", "refunded")) {
      assertThat(day.get("total").get(figure)).isEqualTo(report.get("totals").get(figure));
    }
    assertThat(day.get("dishes").get(0).get("foodSales"))
        .isEqualTo(report.get("topByQuantity").get(0).get("foodSales"));
  }

  @Test
  void cashier_seesOnlyTheirOwn_andSoDoesManagerWhoAsks() {
    sellTheDay();

    JsonNode own = read(cashier, path());
    assertThat(own.has("person")).isTrue();
    assertThat(own.get("total").get("sales").asString()).isEqualTo("6.40");
    assertThat(own.get("sellers")).hasSize(1);
    assertThat(own.get("dishes")).hasSize(1);
    assertThat(read(manager, path() + "?mine=true").get("total").get("sales").asString())
        .isEqualTo("16.20");
    assertThat(read(manager, path() + "?date=2026-01-01").get("total").get("orders").asInt())
        .isZero();
  }

  /** Tips on cards go to whoever took the order, next to the cash that they say they got. */
  @Test
  void tips_areByPerson_onCardsAndInCash() {
    personWithPin(Role.OWNER, OWNER_PIN);
    String order = takeOrder(cashier);
    payCard(order, "6.40", "1.50");
    String refunded = takeOrder(cashier);
    payCard(refunded, "6.40", "3.00");
    withKey(
            onTill(till, OWNER_PIN),
            "/api/v1/orders/%s/card-machine-refunds".formatted(refunded),
            Map.of("kind", "FULL", "reason", "Cold food"))
        .expectStatus()
        .is2xxSuccessful();
    takeOrder(manager);
    assertThat(read(manager, path()).get("tips").get(0).has("cash")).isFalse();

    clockWithTips(cashier, "20.00");
    clockWithTips(manager, "0");

    JsonNode tips = read(manager, path()).get("tips");
    assertThat(tips).hasSize(2);
    assertThat(tips.get(0).get("personId").asString()).isEqualTo(staffId.toString());
    assertThat(tips.get(0).get("onOrders").asString()).isEqualTo("1.50");
    assertThat(tips.get(0).get("cash").asString()).isEqualTo("20.00");
    assertThat(tips.get(1).get("onOrders").asString()).isEqualTo("0.00");
    assertThat(tips.get(1).get("cash").asString()).isEqualTo("0.00");
    assertThat(read(cashier, path()).get("tips")).singleElement().isEqualTo(tips.get(0));
  }

  private static void clockWithTips(ApiSession by, String cashTips) {
    String punches = "/api/v1/me/time-clock/punches";
    by.post(punches, Map.of("id", UUID.randomUUID(), "kind", "CLOCK_IN"))
        .expectStatus()
        .isCreated();
    by.post(punches, Map.of("id", UUID.randomUUID(), "kind", "CLOCK_OUT", "cashTips", cashTips))
        .expectStatus()
        .isCreated();
  }

  private void payCard(String order, String due, String tip) {
    withKey(
            cashier,
            "/api/v1/orders/%s/till-payments".formatted(order),
            Map.of("way", "CARD", "due", due, "tip", tip))
        .expectStatus()
        .isCreated();
  }

  @Test
  void print_withoutReceiptPrinter_saysSo() {
    String jobs = path() + "/print-jobs?date=" + today();
    refused(cashier.post(jobs, null), 409, "NO_PRINTER_FOR_DOCUMENT");
  }

  /** The cashier's two colas, paid and partly given back; the manager's burger and cola. */
  private void sellTheDay() {
    openDrawer(cashier, "100.00");
    String paid = takeOrder(cashier);
    payCash(cashier, paid, "10.00").expectStatus().is2xxSuccessful();
    refundCash(manager, paid, "1.40").expectStatus().is2xxSuccessful();
    takeOrder(
            manager,
            Map.of(
                "lines",
                List.of(
                    Map.of("itemId", menu.burgerId(), "quantity", 1),
                    Map.of("itemId", menu.colaId(), "quantity", 1),
                    Map.of("customItem", Map.of("name", "Bag", "price", "2.07"), "quantity", 1))))
        .expectStatus()
        .isCreated();
    String cancelled = takeOrder(cashier);
    move(manager, cancelled, Map.of("status", "CANCELLED")).expectStatus().isOk();
  }

  private static LocalDate today() {
    return LocalDate.now(ZoneId.of("America/New_York"));
  }

  private String path() {
    return "/api/v1/locations/%s/day-sales".formatted(location);
  }
}

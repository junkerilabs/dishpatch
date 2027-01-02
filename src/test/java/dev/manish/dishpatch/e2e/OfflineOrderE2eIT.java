package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.manish.dishpatch.identity.domain.Role;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** A till sells while its connection is gone, and sends the orders when it is back (KAN-382). */
class OfflineOrderE2eIT extends TillE2eTest {

  private static final ZoneId ZONE = ZoneId.of("America/New_York");
  private static final Instant TAKEN =
      Instant.now().minus(Duration.ofHours(3)).truncatedTo(ChronoUnit.SECONDS);

  @Test
  void order_keepsItsTimeAndNumber_andIsPlacedOnceWhoeverSendsIt() {
    UUID id = UUID.randomUUID();
    JsonNode placed = json(send(cashier, id, TWO_COLAS, "2.50").expectStatus().isCreated());

    assertThat(Instant.parse(placed.get("placedAt").asString())).isEqualTo(TAKEN);
    JsonNode offline = placed.get("offline");
    assertThat(offline.get("number").asString()).isEqualTo("FC-0042");
    assertThat(Instant.parse(offline.get("receivedAt").asString()))
        .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    assertThat(offline.get("tillTotal").asString()).isEqualTo(TWO_COLAS);
    assertThat(offline.get("menuTotal").asString()).isEqualTo(TWO_COLAS);
    assertThat(offline.get("priceDiffers").asBoolean()).isFalse();

    // Its answer was lost, and somebody else is on the till by now.
    JsonNode again = json(send(manager, id, TWO_COLAS, "2.50").expectStatus().isCreated());
    assertThat(again.get("id")).isEqualTo(placed.get("id"));

    // The guest knows the till's number.
    JsonNode found = read(cashier, "/api/v1/orders?search=fc-0042").get("orders");
    assertThat(found).hasSize(1);
    assertThat(found.get(0).get("id")).isEqualTo(placed.get("id"));
    assertThat(found.get(0).get("offline")).isEqualTo(offline);
    openDrawer(cashier, "100.00");
    payCash(cashier, placed.get("id").asString(), TWO_COLAS).expectStatus().is2xxSuccessful();
    assertThat(differences(placed.get("id").asString())).isEmpty();
  }

  @Test
  void orderSoldAtAnotherPrice_keepsIt_andIsFlagged() {
    // The till still sold a cola for 2.00: 4.00, 0.32 tax and the 1.00 restaurant fee.
    JsonNode placed =
        json(send(cashier, UUID.randomUUID(), "5.32", "2.00").expectStatus().isCreated());

    assertThat(placed.get("totals").get("total").asString()).isEqualTo("5.32");
    JsonNode offline = placed.get("offline");
    assertThat(offline.get("tillTotal").asString()).isEqualTo("5.32");
    assertThat(offline.get("menuTotal").asString()).isEqualTo(TWO_COLAS);
    assertThat(offline.get("priceDiffers").asBoolean()).isTrue();
    assertThat(differences(placed.get("id").asString()))
        .containsExactly("FC-0042: the till showed 5.32, the menu asked for 6.40");
  }

  /** The total that the till showed is checked against its own prices too. */
  @Test
  void orderWhoseTotalIsNotItsPrices_isFlagged() {
    JsonNode placed =
        json(send(cashier, UUID.randomUUID(), TWO_COLAS, "2.00").expectStatus().isCreated());

    assertThat(placed.get("totals").get("total").asString()).isEqualTo("5.32");
    assertThat(placed.get("offline").get("priceDiffers").asBoolean()).isTrue();
  }

  @Test
  void dishThatRanOutSince_doesNotStopTheOrder() {
    cashier
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/menu-items/%s/sold-out".formatted(location, menu.colaId()),
            Map.of("soldOut", true),
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();

    refused(takeOrder(cashier, Map.of()), 409, "ITEM_SOLD_OUT");
    send(cashier, UUID.randomUUID(), TWO_COLAS, "2.50").expectStatus().isCreated();
  }

  @Test
  void onlyPairedTills_sendAnOrder_ofTheLastMonth() {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    var office = browser(tenant);
    office.signIn(email, PASSWORD);
    refused(send(office, UUID.randomUUID(), TWO_COLAS, "2.50"), 422, "OFFLINE_ORDER_NOT_AT_TILL");

    Map<String, Object> old = offline(UUID.randomUUID(), TWO_COLAS);
    old.put("takenAt", Instant.now().minus(Duration.ofDays(31)));
    refused(takeOrder(cashier, Map.of("offline", old)), 422, "OFFLINE_ORDER_TOO_OLD");

    // A price of the till's own is for what it sold already.
    refused(takeOrder(cashier, Map.of("lines", colas("2.00"))), 400, "VALIDATION_FAILED");
  }

  @Test
  void clockThatRunsAhead_placesTheOrderNow() {
    Map<String, Object> ahead = offline(UUID.randomUUID(), TWO_COLAS);
    ahead.put("takenAt", Instant.now().plus(Duration.ofHours(2)));
    JsonNode placed = json(takeOrder(cashier, Map.of("offline", ahead)).expectStatus().isCreated());

    assertThat(Instant.parse(placed.get("placedAt").asString()))
        .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
  }

  @Test
  void orderThatTheTillGaveUp_isOnTheDaysSalesOnce_withItsCash() {
    UUID tillOrder = UUID.randomUUID();
    Map<String, Object> report =
        Map.of(
            "number", "FC-0043",
            "total", "6.40",
            "cashTaken", "6.40",
            "takenAt", TAKEN,
            "refusal", "MENU_ITEM_NOT_FOUND",
            "removedBy", managerId,
            "removedAt", Instant.now());

    giveUp(cashier, tillOrder, report).expectStatus().isNoContent();
    giveUp(cashier, tillOrder, report).expectStatus().isNoContent();

    String day = TAKEN.atZone(ZONE).toLocalDate().toString();
    String path = "/api/v1/locations/%s/day-sales?date=%s".formatted(location, day);
    JsonNode sales = read(manager, path);
    assertThat(sales.get("notSent")).hasSize(1);
    assertThat(sales.get("notSent").get(0).get("number").asString()).isEqualTo("FC-0043");
    assertThat(sales.get("notSent").get(0).get("cashTaken").asString()).isEqualTo("6.40");
    assertThat(sales.get("total").get("orders").asInt()).isZero();
    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    "SELECT detail FROM audit_events WHERE action = 'OFFLINE_ORDER_REMOVED' AND"
                        + " target_id = :id")
                .param("id", location.toString())
                .query(String.class)
                .list())
        .containsExactly(
            "FC-0043: 6.40 in cash was taken, and the order was refused: MENU_ITEM_NOT_FOUND");

    // One that arrived after all has its cash on the order.
    UUID arrived = UUID.randomUUID();
    send(cashier, arrived, TWO_COLAS, "2.50").expectStatus().isCreated();
    giveUp(cashier, arrived, report).expectStatus().isNoContent();
    assertThat(read(manager, path).get("notSent")).hasSize(1);
    // The manager took it off, so it isn't on the cashier's own page.
    assertThat(read(cashier, path).get("notSent")).isEmpty();
  }

  private ResponseSpec giveUp(ApiSession by, UUID tillOrder, Map<String, Object> report) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/locations/%s/removed-offline-orders/%s".formatted(location, tillOrder),
        report,
        headers -> {});
  }

  private ResponseSpec send(ApiSession by, UUID id, String total, String unitPrice) {
    return takeOrder(by, Map.of("offline", offline(id, total), "lines", colas(unitPrice)));
  }

  private List<Map<String, Object>> colas(String unitPrice) {
    return List.of(Map.of("itemId", menu.colaId(), "quantity", 2, "unitPrice", unitPrice));
  }

  private static Map<String, Object> offline(UUID id, String total) {
    return new HashMap<>(Map.of("id", id, "number", "FC-0042", "takenAt", TAKEN, "total", total));
  }

  private List<String> differences(String order) {
    return schemaOwner
        .jdbc()
        .sql(
            """
            SELECT detail FROM audit_events
             WHERE action = 'OFFLINE_ORDER_PRICE_DIFFERS' AND target_id = :order
            """)
        .param("order", order)
        .query(String.class)
        .list();
  }
}

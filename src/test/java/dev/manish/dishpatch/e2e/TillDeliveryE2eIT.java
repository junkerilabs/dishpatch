package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * A caller orders for delivery at the till, through to the door (KAN-488), and next time staff find
 * what they had and where it went (KAN-494). Tests have no key for Google's maps, so no address can
 * be looked up; what a zone costs is in {@code CartValidatorTest}.
 */
class TillDeliveryE2eIT extends TillE2eTest {

  private static final Map<String, Object> HOME =
      Map.of(
          "line1", "12 Main St",
          "line2", "Apt 3",
          "city", "New York",
          "region", "NY",
          "postalCode", "10001",
          "countryCode", "US");

  private static final Map<String, Object> MARA = Map.of("name", "Mara", "phone", "+12125550188");

  @Test
  void callersDelivery_goesOutUnpaid_andIsPaidAtTheDoor() {
    refused(takeOrder(cashier, delivery(HOME, false)), 503, "MAPS_NOT_CONFIGURED");
    JsonNode placed = json(takeOrder(cashier, delivery(HOME, true)).expectStatus().isCreated());

    // Two colas are 5.00, 0.40 tax, the 1.00 restaurant fee and the location's 4.00 for delivery.
    assertThat(placed.get("totals").get("deliveryFee").asString()).isEqualTo("4.00");
    assertThat(placed.get("totals").get("total").asString()).isEqualTo("10.40");
    assertThat(placed.get("paymentMethod").asString()).isEqualTo("CASH_ON_DELIVERY");
    assertThat(placed.get("deliveryAddress").get("line1").asString()).isEqualTo("12 Main St");
    assertThat(placed.get("deliveryAddress").get("instructions").asString())
        .isEqualTo("Ring twice");
    String order = placed.get("id").asString();

    JsonNode tickets = read(cashier, "/api/v1/locations/%s/kitchen-tickets".formatted(location));
    assertThat(tickets.toString()).contains(order).doesNotContain("12 Main St", "Ring twice");

    move(cashier, order, Map.of("status", "READY")).expectStatus().isOk();
    move(cashier, order, Map.of("status", "OUT_FOR_DELIVERY")).expectStatus().isOk();
    refused(move(cashier, order, Map.of("status", "DELIVERED")), 422, "ORDER_NOT_PAID");
    refused(change(order, Map.of()), 422, "ORDER_NOT_CHANGEABLE");
    openDrawer(cashier, "100.00");
    payCash(cashier, order, "20.00").expectStatus().is2xxSuccessful();
    move(cashier, order, Map.of("status", "DELIVERED")).expectStatus().isOk();
    JsonNode delivered = order(cashier, order);
    assertThat(delivered.get("status").asString()).isEqualTo("DELIVERED");
    assertThat(delivered.get("payment").asString()).isEqualTo("PAID");
  }

  @Test
  void deliveryWithoutAddress_andAddressWithoutDelivery_areRefused() {
    takeOrder(cashier, Map.of("fulfillment", "DELIVERY")).expectStatus().isBadRequest();
    Map<String, Object> pickup = new HashMap<>(delivery(HOME, true));
    pickup.put("fulfillment", "PICKUP");
    takeOrder(cashier, pickup).expectStatus().isBadRequest();
  }

  @Test
  void changedOrder_becomesDelivery_movesToAnotherAddress_andIsPickedUpAfterAll() {
    String order = takeOrder(cashier);
    refused(change(order, Map.of("fulfillment", "DELIVERY")), 422, "DELIVERY_ADDRESS_MISSING");

    JsonNode sent = json(change(order, delivery(HOME, true)).expectStatus().isOk());
    assertThat(sent.get("totals").get("total").asString()).isEqualTo("10.40");
    assertThat(sent.get("paymentMethod").asString()).isEqualTo("CASH_ON_DELIVERY");

    // The address stays when it is left out, and is not looked up again when it is the same.
    JsonNode same = json(change(order, Map.of("fulfillment", "DELIVERY")).expectStatus().isOk());
    assertThat(same.get("deliveryAddress")).isEqualTo(sent.get("deliveryAddress"));
    JsonNode told =
        json(
            change(order, Map.of("fulfillment", "DELIVERY", "delivery", Map.of("address", HOME)))
                .expectStatus()
                .isOk());
    assertThat(told.get("totals").get("total").asString()).isEqualTo("10.40");
    Map<String, Object> elsewhere = new HashMap<>(HOME);
    elsewhere.put("line1", "99 Far Rd");
    refused(change(order, delivery(elsewhere, false)), 503, "MAPS_NOT_CONFIGURED");
    assertThat(
            json(change(order, delivery(elsewhere, true)).expectStatus().isOk())
                .get("deliveryAddress")
                .get("line1")
                .asString())
        .isEqualTo("99 Far Rd");

    move(cashier, order, Map.of("status", "READY")).expectStatus().isOk();
    JsonNode pickup = json(change(order, Map.of("fulfillment", "PICKUP")).expectStatus().isOk());
    assertThat(pickup.get("totals").get("total").asString()).isEqualTo(TWO_COLAS);
    assertThat(pickup.has("deliveryAddress")).isFalse();
    assertThat(pickup.get("status").asString()).isEqualTo("READY_FOR_PICKUP");
    assertThat(pickup.get("paymentMethod").asString()).isEqualTo("CASH_ON_PICKUP");
  }

  @Test
  void foundCaller_showsTheirOrdersAndAddress_andNoContactDetails() {
    final String first =
        json(takeOrder(cashier, delivery(HOME, true)).expectStatus().isCreated())
            .get("id")
            .asString();
    offerCheeseOnBurgers();
    Map<String, Object> pickup =
        Map.of("fulfillment", "PICKUP", "guest", MARA, "lines", List.of(burger()));
    String second =
        json(takeOrder(cashier, pickup).expectStatus().isCreated()).get("id").asString();
    String cancelled =
        json(takeOrder(cashier, pickup).expectStatus().isCreated()).get("id").asString();
    move(manager, cancelled, Map.of("status", "CANCELLED")).expectStatus().isOk();
    takeOrder(cashier, Map.of("guest", Map.of("name", "Noor", "phone", "+12125550177")))
        .expectStatus()
        .isCreated();

    JsonNode found =
        json(
            cashier
                .post(
                    "/api/v1/locations/%s/customer-searches".formatted(location),
                    Map.of("search", "mara"))
                .expectStatus()
                .isOk());
    String mara = found.get("customers").get(0).get("id").asString();
    JsonNode history = read(cashier, history(mara));

    assertThat(history.get("lastAddress").get("line2").asString()).isEqualTo("Apt 3");
    assertThat(history.get("orders").valueStream().map(order -> order.get("id").asString()))
        .containsExactly(second, first);
    JsonNode line = history.get("orders").get(0).get("lines").get(0);
    assertThat(line.get("itemId").asString()).isEqualTo(menu.burgerId().toString());
    assertThat(line.get("modifiers").get(0).has("choiceId")).isTrue();
    assertThat(history.get("orders").get(1).get("total").asString()).isEqualTo("10.40");
    assertThat(history.toString()).doesNotContain("0188", "Mara");
    owner
        .get("/api/v1/audit-events?action=CUSTOMER_OPENED_AT_TILL")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].targetId")
        .isEqualTo(mara);

    refused(cashier.get(history(UUID.randomUUID().toString())), 422, "CUSTOMER_NOT_FOUND");
    owner.get(history(mara)).expectStatus().isForbidden();
  }

  /** Someone who left an email is told by it, with or without an account. */
  @Test
  void foundGuestWithEmail_showsTheirOrders() {
    Map<String, Object> guest = Map.of("name", "Ines", "email", "ines@example.com");
    String order =
        json(takeOrder(cashier, Map.of("guest", guest, "fulfillment", "PICKUP"))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();

    JsonNode history = read(cashier, history(order));

    assertThat(history.has("lastAddress")).isFalse();
    assertThat(history.get("orders")).hasSize(1);
  }

  private void offerCheeseOnBurgers() {
    UUID extras =
        schemaOwner
            .jdbc()
            .sql("SELECT group_id FROM menu_modifier_choices WHERE id = :cheese")
            .param("cheese", menu.cheeseId())
            .query(UUID.class)
            .single();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/modifier-groups".formatted(menu.burgerId()),
            Map.of("groupIds", List.of(extras)),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
  }

  private String history(String customer) {
    return "/api/v1/locations/%s/customers/%s/orders".formatted(location, customer);
  }

  private Map<String, Object> burger() {
    return Map.of("itemId", menu.burgerId(), "quantity", 1, "choiceIds", List.of(menu.cheeseId()));
  }

  private static Map<String, Object> delivery(Map<String, Object> address, boolean anyway) {
    return Map.of(
        "fulfillment",
        "DELIVERY",
        "guest",
        MARA,
        "delivery",
        Map.of("address", address, "instructions", "Ring twice", "deliverAnyway", anyway));
  }

  /** The same dishes, with something else about the order. */
  private ResponseSpec change(String order, Map<String, Object> more) {
    JsonNode line = order(cashier, order).get("lines").get(0);
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "FOR_HERE");
    body.put("lines", List.of(Map.of("lineId", line.get("lineId").asString(), "quantity", 2)));
    body.putAll(more);
    return cashier.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

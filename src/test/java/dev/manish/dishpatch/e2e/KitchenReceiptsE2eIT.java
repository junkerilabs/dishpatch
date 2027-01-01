package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** The program beside another till says which orders the kitchen has, and tills hear of it. */
class KitchenReceiptsE2eIT extends TillE2eTest {

  private Till link;
  private ApiSession program;
  private ApiSession device;

  @BeforeEach
  void pairProgram() {
    link = pairTill("Old POS link");
    program = signedIn(link);
    device = signedIn(till);
  }

  @Test
  void order_isReceivedOnceConfirmed_andAgainOnlyAfterItsChangeWasToo() {
    String order = takeOrder(cashier);
    assertThat(receivedAt(order)).isNull();
    assertThat(listed(order).get("changedAt")).isNull();

    confirm(Map.of("orderId", order)).expectStatus().isNoContent();
    JsonNode first = receivedAt(order);
    assertThat(Instant.parse(first.asString())).isAfter(Instant.now().minusSeconds(60));
    confirm(Map.of("orderId", order)).expectStatus().isNoContent();
    assertThat(receivedAt(order)).isEqualTo(first);

    change(order);
    assertThat(receivedAt(order)).isNull();
    // What the kitchen has is the order from before the change.
    confirm(Map.of("orderId", order)).expectStatus().isNoContent();
    assertThat(receivedAt(order)).isNull();
    String changedAt = listed(order).get("changedAt").asString();
    confirm(Map.of("orderId", order, "changedAt", changedAt)).expectStatus().isNoContent();
    assertThat(receivedAt(order)).isNotNull();
  }

  @Test
  void confirming_leavesTheOrdersVersionAlone() {
    String order = takeOrder(cashier);
    String version = version(order);

    confirm(Map.of("orderId", order)).expectStatus().isNoContent();

    assertThat(version(order)).isEqualTo(version);
  }

  @Test
  void link_isKnownToTheTill_fromItsFirstCallUntilItStopsOrIsUnpaired() {
    assertThat(json(device.get("/api/v1/device")).hasNonNull("kitchenLink")).isFalse();

    confirm().expectStatus().isNoContent();
    JsonNode heard = json(device.get("/api/v1/device")).get("kitchenLink");
    assertThat(heard.get("name").asString()).isEqualTo("Old POS link");
    assertThat(Instant.parse(heard.get("heardAt").asString()))
        .isAfter(Instant.parse(heard.get("since").asString()));

    program
        .send(HttpMethod.DELETE, path(location), null, headers -> {})
        .expectStatus()
        .isNoContent();
    assertThat(json(device.get("/api/v1/device")).hasNonNull("kitchenLink")).isFalse();

    confirm().expectStatus().isNoContent();
    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, link.id()),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    assertThat(json(device.get("/api/v1/device")).hasNonNull("kitchenLink")).isFalse();
  }

  @Test
  void ticket_saysTheNumberInTheOtherTill_onceTheProgramDoes() {
    String order = takeOrder(cashier);
    confirm(Map.of("orderId", order)).expectStatus().isNoContent();
    assertThat(ticket(order).hasNonNull("otherTillNumber")).isFalse();

    confirm(Map.of("orderId", order, "tillNumber", " 1207 ")).expectStatus().isNoContent();
    confirm(Map.of("orderId", order)).expectStatus().isNoContent();

    assertThat(ticket(order).get("otherTillNumber").asString()).isEqualTo("1207");
    confirm(Map.of("orderId", order, "tillNumber", "x".repeat(41))).expectStatus().isBadRequest();
  }

  private JsonNode ticket(String order) {
    return json(cashier.get("/api/v1/locations/%s/kitchen-tickets?later=true".formatted(location)))
        .valueStream()
        .filter(one -> one.get("orderId").asString().equals(order))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void lockedTill_hearsWhichOrdersTheKitchenLacks_afterTheirFirstMinute() {
    String order = takeOrder(cashier);
    assertThat(missing()).isEmpty();
    confirm().expectStatus().isNoContent();
    schemaOwner
        .jdbc()
        .sql("UPDATE devices SET created_at = created_at - INTERVAL '1 hour' WHERE id = :id")
        .param("id", link.id())
        .update();
    assertThat(missing()).isEmpty();

    schemaOwner
        .jdbc()
        .sql(
            "UPDATE orders SET placed_at = now() - INTERVAL '61 seconds'"
                + " WHERE id = CAST(:id AS uuid)")
        .param("id", order)
        .update();
    JsonNode lacking = missing().getFirst();
    assertThat(lacking.get("orderId").asString()).isEqualTo(order);
    assertThat(lacking.get("orderNumber").asString())
        .isEqualTo(listed(order).get("orderNumber").asString());

    confirm(Map.of("orderId", order)).expectStatus().isNoContent();
    assertThat(missing()).isEmpty();
    change(order);
    assertThat(missing()).isEmpty();
  }

  @Test
  void unknownOrder_isPassedOver_andAnotherLocationIsRefused() {
    String order = takeOrder(cashier);

    confirm(Map.of("orderId", UUID.randomUUID().toString()), Map.of("orderId", order))
        .expectStatus()
        .isNoContent();

    assertThat(receivedAt(order)).isNotNull();
    put(program, saveLocation("elsewhere"), List.of()).expectStatus().isForbidden();
    put(cashier, location, List.of()).expectStatus().isForbidden();
    put(owner, location, List.of()).expectStatus().isForbidden();
  }

  private List<JsonNode> missing() {
    return read(device, path(location) + "/missing").get("orders").valueStream().toList();
  }

  private ApiSession signedIn(Till paired) {
    ApiSession session = browser(tenant);
    session
        .post("/api/v1/auth/device", Map.of("credential", paired.credential()))
        .expectStatus()
        .isOk();
    return session;
  }

  @SafeVarargs
  private ResponseSpec confirm(Map<String, String>... orders) {
    return put(program, location, List.of(orders));
  }

  private static ResponseSpec put(
      ApiSession by, UUID locationId, List<Map<String, String>> orders) {
    return by.send(HttpMethod.PUT, path(locationId), Map.of("orders", orders), headers -> {});
  }

  private static String path(UUID locationId) {
    return "/api/v1/locations/%s/kitchen-receipts".formatted(locationId);
  }

  /** What the tills' list says of the order. */
  private JsonNode receivedAt(String order) {
    return listed(order).get("kitchenReceivedAt");
  }

  private JsonNode listed(String order) {
    return json(cashier.get("/api/v1/orders"))
        .get("orders")
        .valueStream()
        .filter(one -> one.get("id").asString().equals(order))
        .findFirst()
        .orElseThrow();
  }

  private String version(String order) {
    return cashier
        .get("/api/v1/orders/" + order)
        .expectStatus()
        .isOk()
        .returnResult(String.class)
        .getResponseHeaders()
        .getETag();
  }

  private void change(String order) {
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "FOR_HERE");
    body.put("lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 3)));
    cashier
        .send(
            HttpMethod.PUT,
            "/api/v1/orders/%s/staff-order".formatted(order),
            body,
            headers -> headers.set(HttpHeaders.IF_MATCH, version(order)))
        .expectStatus()
        .isOk();
  }
}

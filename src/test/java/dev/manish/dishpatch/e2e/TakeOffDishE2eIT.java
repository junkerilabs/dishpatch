package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Taking a dish off once the kitchen has it asks why, and for a manager (KAN-508). */
class TakeOffDishE2eIT extends TillE2eTest {

  private static final String WHY = "Guest changed their mind";

  @Test
  void dishTheKitchenHas_takesReasonAndManager_andIsInTheDaysReport() {
    String order = takeOrder(cashier);
    String cola = firstLine(order);
    Map<String, Object> oneCola = lines(kept(cola, 1));

    refused(change(cashier, order, oneCola), 422, "TAKE_OFF_NEEDS_REASON");
    refused(change(cashier, order, saying(oneCola, " ")), 422, "TAKE_OFF_NEEDS_REASON");
    refused(change(cashier, order, saying(oneCola, WHY)), 403, "TAKE_OFF_NEEDS_MANAGER");
    // An approval for something else is none.
    String cancel = approval(cashier, "CANCEL_ORDER", Map.of("orderId", order));
    refused(change(cashier, order, approved(oneCola, cancel)), 422, "APPROVAL_NOT_VALID");
    assertThat(order(cashier, order).at("/lines/0/quantity").asInt()).isEqualTo(2);

    String approval = approval(cashier, "TAKE_OFF_DISH", Map.of("orderId", order));
    change(cashier, order, approved(oneCola, approval)).expectStatus().isOk();

    // A manager says why too, and asks nobody.
    Map<String, Object> burger = lines(Map.of("itemId", menu.burgerId(), "quantity", 1));
    refused(change(manager, order, burger), 422, "TAKE_OFF_NEEDS_REASON");
    change(manager, order, saying(burger, "Wrong dish")).expectStatus().isOk();

    List<JsonNode> off = takenOff(manager);
    assertThat(off).hasSize(2);
    assertThat(off.get(0).get("dish").asString()).isEqualTo("Cola");
    assertThat(off.get(0).get("quantity").asInt()).isOne();
    assertThat(off.get(0).get("amount").asString()).isEqualTo("2.50");
    assertThat(off.get(0).get("reason").asString()).isEqualTo(WHY);
    assertThat(off.get(0).get("orderNumber")).isEqualTo(order(manager, order).get("orderNumber"));
    assertThat(off.get(0).has("by")).isTrue();
    assertThat(off.get(0).has("approvedBy")).isTrue();
    assertThat(off.get(1).get("reason").asString()).isEqualTo("Wrong dish");
    assertThat(off.get(1).has("approvedBy")).isFalse();
    // Staff see what they took off themselves.
    assertThat(takenOff(cashier)).containsExactly(off.get(0));
  }

  @Test
  void ownerWhoWantsNoManager_isStillToldWhy() {
    String setting = "/api/v1/admin/locations/%s/take-off-approval".formatted(location);
    assertThat(read(owner, setting).get("needed").asBoolean()).isTrue();
    owner.send(HttpMethod.PUT, setting, Map.of(), headers -> {}).expectStatus().isBadRequest();
    JsonNode saved =
        json(
            owner
                .send(HttpMethod.PUT, setting, Map.of("needed", false), headers -> {})
                .expectStatus()
                .isOk());
    assertThat(saved).isEqualTo(read(owner, setting));
    assertThat(saved.get("needed").asBoolean()).isFalse();
    String order = takeOrder(cashier);
    Map<String, Object> oneCola = lines(kept(firstLine(order), 1));

    refused(change(cashier, order, oneCola), 422, "TAKE_OFF_NEEDS_REASON");
    change(cashier, order, saying(oneCola, WHY)).expectStatus().isOk();

    assertThat(takenOff(manager)).singleElement().matches(off -> !off.has("approvedBy"));
  }

  @Test
  void tillThatCannotAsk_takesTheDishOffAsBefore_andTheReportSaysSo() {
    String order = takeOrder(cashier);

    changeWithoutAsking(cashier, order, lines(kept(firstLine(order), 1))).expectStatus().isOk();

    assertThat(order(cashier, order).at("/lines/0/quantity").asInt()).isOne();
    assertThat(takenOff(manager))
        .singleElement()
        .matches(off -> off.get("reason").asString().equals("No reason, older till"))
        .matches(off -> off.has("by") && !off.has("approvedBy"));
  }

  @Test
  void tillThatAskedOnce_isHeldToIt_andAnotherIsNot() {
    String order = takeOrder(cashier);
    String cola = firstLine(order);
    change(cashier, order, lines(kept(cola, 2), Map.of("itemId", menu.burgerId(), "quantity", 1)))
        .expectStatus()
        .isOk();
    Map<String, Object> noBurger = lines(kept(cola, 2));

    refused(changeWithoutAsking(cashier, order, noBurger), 422, "TAKE_OFF_NEEDS_REASON");
    refused(
        changeWithoutAsking(cashier, order, saying(noBurger, WHY)), 403, "TAKE_OFF_NEEDS_MANAGER");
    assertThat(takenOff(manager)).isEmpty();

    changeWithoutAsking(onTill(pairTill("Old till"), STAFF_PIN), order, noBurger)
        .expectStatus()
        .isOk();
    assertThat(takenOff(manager)).hasSize(1);
  }

  @Test
  void dishTheKitchenDoesNotHave_comesOffWithoutAsking() {
    String order = takeOrder(cashier);
    String cola = firstLine(order);
    change(cashier, order, lines(kept(cola, 2), Map.of("itemId", menu.burgerId(), "quantity", 1)))
        .expectStatus()
        .isOk();
    String burger = order(cashier, order).at("/lines/1/lineId").asString();

    // The same number of colas on other lines is the same colas.
    change(
            cashier,
            order,
            lines(kept(cola, 1), kept(burger, 1), Map.of("itemId", menu.colaId(), "quantity", 1)))
        .expectStatus()
        .isOk();

    // For later, the kitchen has nothing of it yet.
    Instant later = Instant.now().plus(3, ChronoUnit.HOURS);
    schemaOwner
        .jdbc()
        .sql(
            """
            UPDATE orders SET fulfillment = 'PICKUP', requested_time = :at, kitchen_at = :at
             WHERE id = cast(:order AS uuid)
            """)
        .param("at", java.sql.Timestamp.from(later))
        .param("order", order)
        .update();
    Map<String, Object> only = new HashMap<>(lines(kept(cola, 1)));
    only.put("fulfillment", "PICKUP");
    only.put("requestedTime", order(cashier, order).get("requestedTime").asString());
    change(cashier, order, only).expectStatus().isOk();

    assertThat(takenOff(manager)).isEmpty();
  }

  private List<JsonNode> takenOff(ApiSession by) {
    List<JsonNode> off = new ArrayList<>();
    read(by, "/api/v1/locations/%s/day-sales".formatted(location))
        .get("takenOff")
        .forEach(off::add);
    return off;
  }

  private static ResponseSpec change(ApiSession by, String order, Map<String, Object> body) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order?canAskWhy=true".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private static ResponseSpec changeWithoutAsking(
      ApiSession by, String order, Map<String, Object> body) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private String firstLine(String order) {
    return order(cashier, order).at("/lines/0/lineId").asString();
  }

  private static Map<String, Object> kept(String line, int quantity) {
    return Map.of("lineId", line, "quantity", quantity);
  }

  @SafeVarargs
  private static Map<String, Object> lines(Map<String, Object>... lines) {
    return Map.of("fulfillment", "FOR_HERE", "lines", List.of(lines));
  }

  private static Map<String, Object> saying(Map<String, Object> change, String reason) {
    Map<String, Object> more = new HashMap<>(change);
    more.put("takeOffReason", reason);
    return more;
  }

  private static Map<String, Object> approved(Map<String, Object> change, String approval) {
    Map<String, Object> more = saying(change, WHY);
    more.put("approvalId", approval);
    return more;
  }
}

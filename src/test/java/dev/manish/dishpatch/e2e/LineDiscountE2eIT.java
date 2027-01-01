package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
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
 * Staff take something off one dish, give it away or sell it for another price (KAN-490). An order
 * here is two colas at 2.50, 8% tax and a 1.00 restaurant fee.
 */
class LineDiscountE2eIT extends TillE2eTest {

  @Test
  void freeDish_costsNothingAndNoTax_andOnlyWhatWasPaidGoesBack() {
    limit("50");
    String order = takeTwoLines(cashier);
    String line = lineOf(order, 0);

    JsonNode given = json(give(cashier, order, line, free("COMPLAINT")).expectStatus().isOk());

    // Two lines of 5.00: one is free, 0.40 tax on the other and the 1.00 fee.
    JsonNode totals = given.get("totals");
    assertThat(totals.get("subtotal").asString()).isEqualTo("10.00");
    assertThat(totals.get("discount").asString()).isEqualTo("5.00");
    assertThat(totals.get("tax").asString()).isEqualTo("0.40");
    assertThat(totals.get("total").asString()).isEqualTo("6.40");
    JsonNode discount = given.get("lines").get(0).get("discount");
    assertThat(discount.get("kind").asString()).isEqualTo("FREE");
    assertThat(discount.get("amount").asString()).isEqualTo("5.00");
    assertThat(discount.get("units").asInt()).isEqualTo(2);
    assertThat(discount.get("reason").asString()).isEqualTo("COMPLAINT");
    assertThat(discount.has("value")).isFalse();
    assertThat(given.get("lines").get(1).has("discount")).isFalse();
    assertThat(given.has("staffDiscount")).isFalse();

    openDrawer(cashier, "0");
    payCash(cashier, order, "6.40").expectStatus().isCreated();
    refused(give(manager, order, line, free("COMPLAINT")), 422, "DISCOUNT_NOT_ALLOWED");
    refused(remove(manager, order, line), 422, "DISCOUNT_NOT_ALLOWED");
  }

  @Test
  void percentAmountAndPrice_replaceEachOther_andGoAway() {
    String order = takeOrder(manager);
    String line = lineOf(order, 0);

    assertThat(off(give(manager, order, line, body("PERCENT", "15", "REGULAR_GUEST"))))
        .isEqualTo("0.75");
    assertThat(off(give(manager, order, line, body("AMOUNT", "1.20", "MISTAKE"))))
        .isEqualTo("1.20");
    JsonNode cheaper =
        json(give(manager, order, line, body("PRICE", "2.00", "PROMOTION")).expectStatus().isOk());
    assertThat(cheaper.get("totals").get("discount").asString()).isEqualTo("1.00");
    assertThat(cheaper.get("lines").get(0).get("unitPrice").asString()).isEqualTo("2.50");
    assertThat(cheaper.get("lines").get(0).get("discount").get("value").asString())
        .isEqualTo("2.00");
    refused(
        give(manager, order, line, body("PRICE", "2.50", "PROMOTION")), 400, "VALIDATION_FAILED");

    JsonNode back = json(remove(manager, order, line).expectStatus().isOk());
    assertThat(back.get("totals").get("total").asString()).isEqualTo(TWO_COLAS);
    assertThat(back.get("lines").get(0).has("discount")).isFalse();
    remove(manager, order, line).expectStatus().isOk();
  }

  /** The limit is for all that staff take off together, so small steps don't pass it. */
  @Test
  void limit_countsEveryDiscountOfTheOrder() {
    limit("20");
    String order = takeTwoLines(cashier);
    String first = lineOf(order, 0);
    String second = lineOf(order, 1);

    give(cashier, order, first, body("AMOUNT", "1.50", "LONG_WAIT")).expectStatus().isOk();
    Map<String, Object> more = body("AMOUNT", "1.00", "LONG_WAIT");
    refused(give(cashier, order, second, more), 403, "DISCOUNT_NEEDS_MANAGER");
    Map<String, Object> whole = new HashMap<>(Map.of("percent", "10", "reason", "LONG_WAIT"));
    refused(giveWhole(cashier, order, whole), 403, "DISCOUNT_NEEDS_MANAGER");
    give(cashier, order, second, body("AMOUNT", "0.50", "LONG_WAIT")).expectStatus().isOk();

    more.put("approvalId", discountApproval(order, "1.00"));
    give(cashier, order, second, more).expectStatus().isOk();
    // Less than a manager agreed to needs nobody.
    JsonNode less =
        json(
            give(cashier, order, second, body("AMOUNT", "0.75", "LONG_WAIT"))
                .expectStatus()
                .isOk());
    assertThat(less.get("totals").get("discount").asString()).isEqualTo("2.25");
    refused(
        give(cashier, order, second, body("AMOUNT", "0.80", "LONG_WAIT")),
        403,
        "DISCOUNT_NEEDS_MANAGER");
  }

  @Test
  void wholeOrderPercent_comesOffWhatTheDishesCostThen() {
    String order = takeTwoLines(manager);
    giveWhole(manager, order, Map.of("percent", "10", "reason", "REGULAR_GUEST"))
        .expectStatus()
        .isOk();

    JsonNode both =
        json(give(manager, order, lineOf(order, 0), free("COMPLAINT")).expectStatus().isOk());

    assertThat(both.get("staffDiscount").get("amount").asString()).isEqualTo("0.50");
    assertThat(both.get("totals").get("discount").asString()).isEqualTo("5.50");
    assertThat(both.get("totals").get("tax").asString()).isEqualTo("0.36");

    JsonNode back = json(remove(manager, order, lineOf(order, 0)).expectStatus().isOk());
    assertThat(back.get("staffDiscount").get("amount").asString()).isEqualTo("1.00");
  }

  /** More of a free dish costs the full price, and taking the others off gives no more away. */
  @Test
  void changingTheOrder_keepsTheDiscountToWhatItWasGivenFor() {
    limit("50");
    takeOffWithoutManager();
    String order = takeTwoLines(cashier);
    String first = lineOf(order, 0);
    String second = lineOf(order, 1);
    give(cashier, order, first, free("COMPLAINT")).expectStatus().isOk();

    JsonNode more = json(change(cashier, order, Map.of(first, 5, second, 2)).expectStatus().isOk());
    assertThat(more.get("totals").get("subtotal").asString()).isEqualTo("17.50");
    assertThat(more.get("totals").get("discount").asString()).isEqualTo("5.00");

    JsonNode alone = json(change(cashier, order, Map.of(first, 2)).expectStatus().isOk());
    assertThat(alone.get("totals").get("subtotal").asString()).isEqualTo("5.00");
    assertThat(alone.get("totals").get("discount").asString()).isEqualTo("2.50");
    JsonNode discount = alone.get("lines").get(0).get("discount");
    assertThat(discount.get("amount").asString()).isEqualTo("2.50");
    assertThat(discount.get("limitedFrom").asString()).isEqualTo("5.00");
  }

  @Test
  void guestsPayForTheirOwnDishes_andTheFreeOneIsFree() {
    openDrawer(manager, "0");
    String order = takeTwoLines(manager);
    String free = lineOf(order, 0);
    give(manager, order, free, free("COMPLAINT")).expectStatus().isOk();

    refused(quote(order, free, 2), 422, "PART_PAYMENT_INVALID");
    // One of the two colas that cost something: half of 5.00, 0.40 tax and the 1.00 fee.
    JsonNode half = json(quote(order, lineOf(order, 1), 1).expectStatus().isOk());

    assertThat(half.get("amount").asString()).isEqualTo("3.20");
  }

  @Test
  void invalidDiscounts_areRefused() {
    String order = takeOrder(cashier);
    String line = lineOf(order, 0);
    Map<String, Object> freeWithValue = free("MISTAKE");
    freeWithValue.put("value", "1.00");
    for (Map<String, Object> invalid :
        List.of(
            freeWithValue,
            body("PERCENT", null, "MISTAKE"),
            body("PERCENT", "0", "MISTAKE"),
            body("PERCENT", "100.01", "MISTAKE"),
            body("AMOUNT", "-1", "MISTAKE"),
            body("AMOUNT", "1.005", "MISTAKE"),
            body("AMOUNT", "1", "OTHER"),
            body(null, "1", "MISTAKE"))) {
      refused(give(manager, order, line, invalid), 400, "VALIDATION_FAILED");
    }
    refused(
        give(manager, order, UUID.randomUUID().toString(), free("MISTAKE")),
        404,
        "ORDER_NOT_FOUND");
    manager
        .send(HttpMethod.PUT, path(order, line), free("MISTAKE"), headers -> {})
        .expectStatus()
        .isEqualTo(428);
  }

  @Test
  void salesReport_saysWhoGaveWhat() {
    limit("100");
    String mine = takeTwoLines(cashier);
    give(cashier, mine, lineOf(mine, 0), free("COMPLAINT")).expectStatus().isOk();
    give(cashier, mine, lineOf(mine, 1), body("AMOUNT", "1.00", "MISTAKE")).expectStatus().isOk();
    String whole = takeOrder(cashier);
    giveWhole(manager, whole, Map.of("percent", "20", "reason", "COMPLAINT")).expectStatus().isOk();

    JsonNode sales = read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);

    JsonNode people = sales.get("discountsByPerson");
    assertThat(people).hasSize(2);
    JsonNode first = people.get(0);
    assertThat(first.get("userId").asString()).isEqualTo(staffId.toString());
    assertThat(first.get("name").asString()).isNotBlank();
    assertThat(first.get("orders").asInt()).isEqualTo(1);
    assertThat(first.get("amount").asString()).isEqualTo("6.00");
    assertThat(first.get("dishes").asString()).isEqualTo("1.00");
    assertThat(first.get("freeDishes").asInt()).isEqualTo(2);
    assertThat(first.get("freeAmount").asString()).isEqualTo("5.00");
    assertThat(people.get(1).get("userId").asString()).isEqualTo(managerId.toString());
    assertThat(people.get(1).get("wholeOrders").asString()).isEqualTo("1.00");
    JsonNode reasons = sales.get("staffDiscounts");
    assertThat(reasons.get(0).get("reason").asString()).isEqualTo("COMPLAINT");
    assertThat(reasons.get(0).get("orders").asInt()).isEqualTo(2);
    assertThat(reasons.get(0).get("amount").asString()).isEqualTo("6.00");
  }

  private ResponseSpec quote(String order, String line, int quantity) {
    return manager.post(
        "/api/v1/orders/%s/till-payments/quote".formatted(order),
        Map.of("items", List.of(Map.of("lineId", line, "units", quantity))));
  }

  private String takeTwoLines(ApiSession by) {
    String order = takeOrder(by);
    JsonNode line = order(by, order).get("lines").get(0);
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "FOR_HERE");
    body.put(
        "lines",
        List.of(
            Map.of("lineId", line.get("lineId").asString(), "quantity", 2),
            Map.of("itemId", line.get("itemId").asString(), "quantity", 2)));
    send(by, HttpMethod.PUT, "/api/v1/orders/%s/staff-order".formatted(order), body)
        .expectStatus()
        .isOk();
    return order;
  }

  private ResponseSpec change(ApiSession by, String order, Map<String, Integer> quantities) {
    List<Map<String, Object>> lines = new ArrayList<>();
    quantities.forEach((line, quantity) -> lines.add(Map.of("lineId", line, "quantity", quantity)));
    return send(
        by,
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order".formatted(order),
        Map.of(
            "fulfillment",
            "FOR_HERE",
            "lines",
            lines,
            "takeOffReason",
            "Guest changed their mind"));
  }

  private String lineOf(String order, int index) {
    return order(manager, order).get("lines").get(index).get("lineId").asString();
  }

  private String discountApproval(String order, String amount) {
    return approval(cashier, "DISCOUNT", Map.of("orderId", order, "amount", amount));
  }

  private void limit(String percent) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/staff-discount-limit".formatted(location),
            Map.of("percent", percent),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private static String off(ResponseSpec given) {
    JsonNode order = json(given.expectStatus().isOk());
    return order.get("lines").get(0).get("discount").get("amount").asString();
  }

  private static Map<String, Object> free(String reason) {
    return body("FREE", null, reason);
  }

  private static Map<String, Object> body(String kind, String value, String reason) {
    Map<String, Object> body = new HashMap<>();
    body.put("kind", kind);
    body.put("value", value);
    body.put("reason", reason);
    return body;
  }

  private static String path(String order, String line) {
    return "/api/v1/orders/%s/lines/%s/staff-discount".formatted(order, line);
  }

  private static ResponseSpec give(
      ApiSession by, String order, String line, Map<String, Object> body) {
    return send(by, HttpMethod.PUT, path(order, line), body);
  }

  private static ResponseSpec giveWhole(ApiSession by, String order, Map<String, Object> body) {
    return send(by, HttpMethod.PUT, "/api/v1/orders/%s/staff-discount".formatted(order), body);
  }

  private static ResponseSpec remove(ApiSession by, String order, String line) {
    return send(by, HttpMethod.DELETE, path(order, line), null);
  }

  private static ResponseSpec send(ApiSession by, HttpMethod method, String path, Object body) {
    return by.send(method, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

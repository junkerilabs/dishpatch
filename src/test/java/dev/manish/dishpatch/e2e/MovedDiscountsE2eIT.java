package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * What staff took off a dish goes along when it moves to another check (KAN-489, KAN-490), and an
 * exempt buyer's dishes stay untaxed (KAN-491). An order here is two lines of two colas at 2.50.
 */
class MovedDiscountsE2eIT extends TillE2eTest {

  /** A cashier may give next to nothing here, so what stays is what a manager agreed to. */
  @BeforeEach
  void limitStaff() {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/staff-discount-limit".formatted(location),
            Map.of("percent", "1"),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  @Test
  void freeDishes_areFreeOnBothChecks() {
    String order = takeTwoLines();
    String line = lineOf(order, 0);
    discount(order, line, "FREE", null);

    JsonNode split = json(move(order, Map.of("lines", List.of(units(line, 1)))));

    assertThat(split.at("/to/totals/discount").asString()).isEqualTo("2.50");
    assertThat(split.at("/to/totals/total").asString()).isEqualTo("0.00");
    assertThat(split.at("/to/lines/0/discount/units").asInt()).isEqualTo(1);
    assertThat(split.at("/from/totals/discount").asString()).isEqualTo("2.50");
    assertThat(split.at("/from/lines/0/discount/units").asInt()).isEqualTo(1);
    assertThat(split.at("/from/lines/1").has("discount")).isFalse();
  }

  @Test
  void amountOffLine_isShared_andComesTogetherAgain() {
    String order = takeTwoLines();
    String line = lineOf(order, 0);
    discount(order, line, "AMOUNT", "1.01");

    JsonNode split = json(move(order, Map.of("lines", List.of(units(line, 1)))));
    assertThat(split.at("/to/totals/discount").asString()).isEqualTo("0.50");
    assertThat(split.at("/from/totals/discount").asString()).isEqualTo("0.51");

    JsonNode both = json(move(split.at("/to/id").asString(), Map.of("toOrderId", order)));
    assertThat(both.at("/from/status").asString()).isEqualTo("CANCELLED");
    assertThat(both.at("/from/totals/discount").asString()).isEqualTo("0.00");
    assertThat(both.at("/to/totals/subtotal").asString()).isEqualTo("10.00");
    assertThat(both.at("/to/totals/discount").asString()).isEqualTo("1.01");
  }

  @Test
  void discountOnTheWholeCheck_doesNotGoAlong() {
    String order = takeTwoLines();
    send(
            manager,
            "/api/v1/orders/%s/staff-discount".formatted(order),
            Map.of("percent", "10", "reason", "REGULAR_GUEST"))
        .expectStatus()
        .isOk();

    refused(tryMove(order, Map.of("toOrderId", takeTwoLines())), 422, "ORDER_NOT_JOINABLE");
  }

  @Test
  void exemptBuyersChecks_stayUntaxed_andApartFromTaxedOnes() {
    String order = takeTwoLines();
    send(
            manager,
            "/api/v1/orders/%s/tax-exemption".formatted(order),
            Map.of("name", "Lincoln School", "number", "E-123456"))
        .expectStatus()
        .isOk();

    JsonNode split = json(move(order, Map.of("lines", List.of(units(lineOf(order, 0), 1)))));

    assertThat(split.at("/to/totals/tax").asString()).isEqualTo("0.00");
    assertThat(split.at("/to/totals/taxExemption/number").asString()).isEqualTo("E-123456");
    assertThat(split.at("/from/totals/tax").asString()).isEqualTo("0.00");
    String taxed = takeTwoLines();
    refused(tryMove(taxed, Map.of("toOrderId", order)), 422, "ORDER_NOT_JOINABLE");
    refused(tryMove(order, Map.of("toOrderId", taxed)), 422, "ORDER_NOT_JOINABLE");
    move(split.at("/to/id").asString(), Map.of("toOrderId", order));
  }

  private String takeTwoLines() {
    String order = takeOrder(cashier);
    JsonNode line = order(cashier, order).get("lines").get(0);
    send(
            cashier,
            "/api/v1/orders/%s/staff-order".formatted(order),
            Map.of(
                "fulfillment",
                "FOR_HERE",
                "lines",
                List.of(
                    units(line.get("lineId").asString(), 2),
                    Map.of("itemId", line.get("itemId").asString(), "quantity", 2))))
        .expectStatus()
        .isOk();
    return order;
  }

  private void discount(String order, String line, String kind, String value) {
    Map<String, Object> body = new HashMap<>();
    body.put("kind", kind);
    body.put("value", value);
    body.put("reason", "COMPLAINT");
    send(manager, "/api/v1/orders/%s/lines/%s/staff-discount".formatted(order, line), body)
        .expectStatus()
        .isOk();
  }

  private String lineOf(String order, int index) {
    return order(cashier, order).get("lines").get(index).get("lineId").asString();
  }

  private static Map<String, Object> units(String line, int quantity) {
    return Map.of("lineId", line, "quantity", quantity);
  }

  private ResponseSpec move(String order, Map<String, Object> body) {
    return tryMove(order, body).expectStatus().isOk();
  }

  private ResponseSpec tryMove(String order, Map<String, Object> body) {
    return cashier.send(
        HttpMethod.POST,
        "/api/v1/orders/%s/moved-lines".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private static ResponseSpec send(ApiSession by, String path, Map<String, Object> body) {
    return by.send(HttpMethod.PUT, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

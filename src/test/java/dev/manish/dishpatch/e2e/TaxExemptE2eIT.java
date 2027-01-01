package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * Staff leave the sales tax off an order for an exempt buyer (KAN-491). An order here is two colas
 * at 2.50, 8% tax and a 1.00 restaurant fee.
 */
class TaxExemptE2eIT extends TillE2eTest {

  private static final Map<String, Object> SCHOOL =
      Map.of("name", " Lincoln School ", "number", "E-123456");

  @Test
  void manager_takesTheTaxOff_andItStaysOffWhenTheDishesChange() {
    String order = takeOrder(manager);

    JsonNode exempt = json(exempt(manager, order, SCHOOL).expectStatus().isOk()).get("totals");

    assertThat(exempt.get("tax").asString()).isEqualTo("0.00");
    assertThat(exempt.get("total").asString()).isEqualTo("6.00");
    assertThat(exempt.get("taxExemption").get("name").asString()).isEqualTo("Lincoln School");
    assertThat(exempt.get("taxExemption").get("number").asString()).isEqualTo("E-123456");

    JsonNode more = json(change(order, 4).expectStatus().isOk()).get("totals");
    assertThat(more.get("subtotal").asString()).isEqualTo("10.00");
    assertThat(more.get("tax").asString()).isEqualTo("0.00");
    assertThat(more.get("total").asString()).isEqualTo("11.00");

    JsonNode discounted =
        json(
            send(
                    manager,
                    HttpMethod.PUT,
                    "/api/v1/orders/%s/staff-discount".formatted(order),
                    Map.of("percent", "10", "reason", "REGULAR_GUEST"))
                .expectStatus()
                .isOk());
    assertThat(discounted.get("totals").get("total").asString()).isEqualTo("10.00");

    JsonNode taxed = json(charge(manager, order).expectStatus().isOk());
    assertThat(taxed.get("totals").get("tax").asString()).isEqualTo("0.72");
    assertThat(taxed.get("totals").has("taxExemption")).isFalse();
    assertThat(taxed.get("staffDiscount").get("amount").asString()).isEqualTo("1.00");
    charge(manager, order).expectStatus().isOk();
  }

  @Test
  void staff_needManagersPin_forThisOrder() {
    String order = takeOrder(cashier);
    refused(exempt(cashier, order, SCHOOL), 403, "TAX_EXEMPTION_NEEDS_MANAGER");

    Map<String, Object> approved = new HashMap<>(SCHOOL);
    approved.put("approvalId", approval(cashier, "DISCOUNT", Map.of("orderId", order)));
    refused(exempt(cashier, order, approved), 422, "APPROVAL_NOT_VALID");
    approved.put("approvalId", approval(cashier, "TAX_EXEMPT", Map.of("orderId", order)));
    String another = takeOrder(cashier);
    refused(exempt(cashier, another, approved), 422, "APPROVAL_NOT_VALID");

    exempt(cashier, order, approved).expectStatus().isOk();
    // Charging it again is no loss to anybody.
    charge(cashier, order).expectStatus().isOk();
  }

  @Test
  void paidOrder_keepsItsTax_andRefundGivesBackWhatWasPaid() {
    openDrawer(manager, "0");
    String order = takeOrder(manager);
    exempt(manager, order, SCHOOL).expectStatus().isOk();
    payCash(manager, order, "6.00").expectStatus().isCreated();

    refused(charge(manager, order), 422, "TAX_EXEMPTION_NOT_ALLOWED");
    String taxed = takeOrder(manager);
    payCash(manager, taxed, TWO_COLAS).expectStatus().isCreated();
    refused(exempt(manager, taxed, SCHOOL), 422, "TAX_EXEMPTION_NOT_ALLOWED");

    String line = order(manager, order).get("lines").get(0).get("lineId").asString();
    JsonNode one =
        json(
            manager
                .post(
                    "/api/v1/orders/%s/refunds/quote".formatted(order),
                    Map.of("kind", "ITEMS", "items", List.of(Map.of("lineId", line, "units", 1))))
                .expectStatus()
                .isOk());
    assertThat(one.get("amount").asString()).isEqualTo("2.50");
  }

  @Test
  void salesReport_listsThemApart_withTheNameAndTheNumber() {
    String order = takeOrder(manager);
    exempt(manager, order, SCHOOL).expectStatus().isOk();
    takeOrder(manager);

    JsonNode sales = read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);

    assertThat(sales.get("totals").get("tax").asString()).isEqualTo("0.40");
    assertThat(sales.get("totals").get("taxExemptSales").asString()).isEqualTo("5.00");
    JsonNode exempt = sales.get("taxExempt");
    assertThat(exempt).hasSize(1);
    assertThat(exempt.get(0).get("orderId").asString()).isEqualTo(order);
    assertThat(exempt.get(0).get("name").asString()).isEqualTo("Lincoln School");
    assertThat(exempt.get(0).get("number").asString()).isEqualTo("E-123456");
    assertThat(exempt.get(0).get("foodSales").asString()).isEqualTo("5.00");
    assertThat(exempt.get(0).get("orderNumber").asString()).isNotBlank();
  }

  @Test
  void buyer_needsNameAndNumber() {
    String order = takeOrder(manager);
    for (Map<String, Object> invalid :
        List.<Map<String, Object>>of(
            Map.of("name", "Lincoln School"),
            Map.of("number", "E-1"),
            Map.of("name", " ", "number", "E-1"),
            Map.of("name", "Lincoln School", "number", " "),
            Map.of("name", "x".repeat(101), "number", "E-1"),
            Map.of("name", "Lincoln School", "number", "9".repeat(41)))) {
      refused(exempt(manager, order, invalid), 400, "VALIDATION_FAILED");
    }
    manager.send(HttpMethod.PUT, path(order), SCHOOL, headers -> {}).expectStatus().isEqualTo(428);
  }

  private ResponseSpec change(String order, int quantity) {
    String line = order(manager, order).get("lines").get(0).get("lineId").asString();
    return send(
        manager,
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order".formatted(order),
        Map.of(
            "fulfillment",
            "FOR_HERE",
            "lines",
            List.of(Map.of("lineId", line, "quantity", quantity))));
  }

  private static String path(String order) {
    return "/api/v1/orders/%s/tax-exemption".formatted(order);
  }

  private static ResponseSpec exempt(ApiSession by, String order, Map<String, Object> body) {
    return send(by, HttpMethod.PUT, path(order), body);
  }

  private static ResponseSpec charge(ApiSession by, String order) {
    return send(by, HttpMethod.DELETE, path(order), null);
  }

  private static ResponseSpec send(ApiSession by, HttpMethod method, String path, Object body) {
    return by.send(method, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

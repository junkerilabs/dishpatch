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

/** Staff take something off an order they took, up to what the owner allows (KAN-376). */
class StaffDiscountE2eIT extends TillE2eTest {

  @Test
  void withinTheLimit_comesOffBeforeTax_andTheGuestPaysTheRest() {
    limit("10");
    final String session = openDrawer(cashier, "0").get("id").asString();
    String order = takeOrder(cashier);

    JsonNode discounted =
        json(give(cashier, order, percent("10", "REGULAR_GUEST")).expectStatus().isOk());

    // 5.00 less 0.50, 0.36 tax and the 1.00 restaurant fee.
    JsonNode totals = discounted.get("totals");
    assertThat(totals.get("discount").asString()).isEqualTo("0.50");
    assertThat(totals.get("tax").asString()).isEqualTo("0.36");
    assertThat(totals.get("total").asString()).isEqualTo("5.86");
    JsonNode given = discounted.get("staffDiscount");
    assertThat(given.get("amount").asString()).isEqualTo("0.50");
    assertThat(given.get("percent").asString()).isEqualTo("10.00");
    assertThat(given.get("reason").asString()).isEqualTo("REGULAR_GUEST");
    assertThat(given.has("note")).isFalse();

    JsonNode paid = json(payCash(cashier, order, "6").expectStatus().isCreated());
    assertThat(paid.get("amount").asString()).isEqualTo("5.86");
    assertThat(paid.get("change").asString()).isEqualTo("0.14");
    refused(give(manager, order, percent("50", "COMPLAINT")), 422, "DISCOUNT_NOT_ALLOWED");
    refused(remove(manager, order), 422, "DISCOUNT_NOT_ALLOWED");
    // The drawer's report counts it.
    JsonNode report = read(manager, drawers() + "/" + session);
    assertThat(report.get("discounts").asString()).isEqualTo("0.50");
    assertThat(report.get("discountedOrders").asInt()).isEqualTo(1);
    assertThat(report.get("expected").asString()).isEqualTo("5.86");
  }

  @Test
  void aboveTheLimit_needsManager_andTheAuditLogNamesBoth() {
    limit("10");
    String order = takeOrder(cashier);

    refused(give(cashier, order, percent("12", "MISTAKE")), 403, "DISCOUNT_NEEDS_MANAGER");
    Map<String, Object> two = amount("2.00", "COMPLAINT", "Cold soup");
    refused(give(cashier, order, two), 403, "DISCOUNT_NEEDS_MANAGER");
    // An approval is for one order.
    two.put("approvalId", discountApproval(takeOrder(cashier), "2.00"));
    refused(give(cashier, order, two), 422, "APPROVAL_NOT_VALID");
    two.put("approvalId", discountApproval(order, "2.00"));

    JsonNode discounted = json(give(cashier, order, two).expectStatus().isOk());

    // 3.00, 0.24 tax and the 1.00 restaurant fee.
    assertThat(discounted.get("totals").get("total").asString()).isEqualTo("4.24");
    assertThat(discounted.get("staffDiscount").get("note").asString()).isEqualTo("Cold soup");
    assertThat(discounted.get("staffDiscount").has("percent")).isFalse();
    JsonNode event =
        read(owner, "/api/v1/audit-events?action=STAFF_DISCOUNT_GIVEN").get("content").get(0);
    assertThat(event.get("actorId").asString()).isEqualTo(staffId.toString());
    assertThat(event.get("targetId").asString()).isEqualTo(order);
    JsonNode approved =
        read(owner, "/api/v1/audit-events?action=ACTION_APPROVED").get("content").get(0);
    assertThat(approved.get("actorId").asString()).isEqualTo(managerId.toString());
    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    """
                    select detail from audit_events
                     where tenant_id = :tenantId and action = 'STAFF_DISCOUNT_GIVEN'
                    """)
                .param("tenantId", tenant.getId())
                .query(String.class)
                .single())
        .isEqualTo("2.00 USD, COMPLAINT, approved by user %s".formatted(managerId));
  }

  /** A percent is approved as the money it takes off. */
  @Test
  void approval_isForTheAmountTheManagerSaw() {
    String order = takeOrder(cashier);
    String approval = discountApproval(order, "1.00");

    for (Map<String, Object> more :
        List.of(
            amount("5.00", "COMPLAINT", null),
            amount("1.01", "COMPLAINT", null),
            percent("100", "COMPLAINT"))) {
      more.put("approvalId", approval);
      refused(give(cashier, order, more), 422, "APPROVAL_NOT_VALID");
    }
    Map<String, Object> asApproved = percent("20", "COMPLAINT");
    asApproved.put("approvalId", approval(cashier, "DISCOUNT", Map.of("orderId", order)));
    refused(give(cashier, order, asApproved), 422, "APPROVAL_NOT_VALID");
    asApproved.put("approvalId", approval);

    JsonNode discounted = json(give(cashier, order, asApproved).expectStatus().isOk());

    assertThat(discounted.get("staffDiscount").get("amount").asString()).isEqualTo("1.00");
  }

  /** Until an owner says otherwise every staff discount needs a manager. */
  @Test
  void limit_startsAtNothing_andOnlyAnOwnerChangesIt() {
    String order = takeOrder(cashier);

    refused(give(cashier, order, percent("1", "MISTAKE")), 403, "DISCOUNT_NEEDS_MANAGER");
    give(manager, order, percent("100", "STAFF_MEAL")).expectStatus().isOk();
    JsonNode free = order(cashier, order);
    assertThat(free.get("totals").get("total").asString()).isEqualTo("1.00");

    String path = limitPath();
    for (ApiSession other : new ApiSession[] {cashier, manager}) {
      put(other, path, Map.of("percent", "50")).expectStatus().isForbidden();
    }
    put(owner, path, Map.of("percent", "101")).expectStatus().isBadRequest();
    assertThat(limit("12.5").get("staffDiscountLimit").asString()).isEqualTo("12.50");
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/staff-discount-limit".formatted(UUID.randomUUID()),
            Map.of("percent", "5"),
            headers -> {})
        .expectStatus()
        .isNotFound();
  }

  /** A new discount replaces the last, so small steps don't add up past the limit. */
  @Test
  void discount_isReplacedAndTakenBack_byWhoeverReadTheOrder() {
    limit("20");
    String order = takeOrder(cashier);
    give(cashier, order, percent("20", "LONG_WAIT")).expectStatus().isOk();
    JsonNode replaced =
        json(give(cashier, order, amount("1.00", "PROMOTION", null)).expectStatus().isOk());
    assertThat(replaced.get("totals").get("discount").asString()).isEqualTo("1.00");

    put(cashier, path(order), percent("5", "MISTAKE")).expectStatus().isEqualTo(428);
    refused(
        cashier.send(
            HttpMethod.PUT,
            path(order),
            percent("5", "MISTAKE"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\"")),
        412,
        "PRECONDITION_FAILED");
    JsonNode back = json(remove(cashier, order).expectStatus().isOk());
    assertThat(back.get("totals").get("total").asString()).isEqualTo(TWO_COLAS);
    assertThat(back.has("staffDiscount")).isFalse();
    remove(cashier, order).expectStatus().isOk();
  }

  @Test
  void invalidDiscounts_areRefused() {
    String order = takeOrder(cashier);
    Map<String, Object> both = percent("5", "MISTAKE");
    both.put("amount", "1.00");
    for (Map<String, Object> invalid :
        new Map[] {
          both,
          percent("0", "MISTAKE"),
          percent("100.01", "MISTAKE"),
          percent(null, "MISTAKE"),
          percent("5", null),
          percent("5", "OTHER"),
          amount("-1", "MISTAKE", null)
        }) {
      refused(give(manager, order, invalid), 400, "VALIDATION_FAILED");
    }
    refused(
        give(manager, UUID.randomUUID().toString(), percent("5", "MISTAKE")),
        404,
        "ORDER_NOT_FOUND");
  }

  @Test
  void salesReport_addsDiscountsUpByReason() {
    give(manager, takeOrder(cashier), percent("10", "COMPLAINT")).expectStatus().isOk();
    give(manager, takeOrder(cashier), percent("20", "COMPLAINT")).expectStatus().isOk();
    give(manager, takeOrder(cashier), percent("100", "STAFF_MEAL")).expectStatus().isOk();
    String cancelled = takeOrder(cashier);
    give(manager, cancelled, percent("50", "MISTAKE")).expectStatus().isOk();
    move(manager, cancelled, Map.of("status", "CANCELLED")).expectStatus().isOk();

    JsonNode sales = read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);

    JsonNode reasons = sales.get("staffDiscounts");
    assertThat(reasons).hasSize(2);
    assertThat(reasons.get(0).get("reason").asString()).isEqualTo("STAFF_MEAL");
    assertThat(reasons.get(0).get("amount").asString()).isEqualTo("5.00");
    assertThat(reasons.get(1).get("reason").asString()).isEqualTo("COMPLAINT");
    assertThat(reasons.get(1).get("orders").asInt()).isEqualTo(2);
    assertThat(reasons.get(1).get("amount").asString()).isEqualTo("1.50");
    // 4.50, 4.00 and 0.00 of food.
    assertThat(sales.get("totals").get("foodSales").asString()).isEqualTo("8.50");
  }

  @Test
  void cancellingAnOrderTakenAtTill_needsManager() {
    String order = takeOrder(cashier);
    Map<String, Object> cancel = new HashMap<>(Map.of("status", "CANCELLED"));

    refused(move(cashier, order, cancel), 403, "ORDER_CANCEL_NEEDS_MANAGER");
    cancel.put("approvalId", approval(cashier, "CANCEL_ORDER", Map.of("orderId", order)));
    move(cashier, order, cancel).expectStatus().isOk();
    refused(give(manager, order, percent("5", "MISTAKE")), 422, "DISCOUNT_NOT_ALLOWED");
  }

  private String discountApproval(String order, String amount) {
    return approval(cashier, "DISCOUNT", Map.of("orderId", order, "amount", amount));
  }

  private JsonNode limit(String percent) {
    return json(put(owner, limitPath(), Map.of("percent", percent)).expectStatus().isOk());
  }

  private String limitPath() {
    return "/api/v1/admin/locations/%s/staff-discount-limit".formatted(location);
  }

  private static String path(String order) {
    return "/api/v1/orders/%s/staff-discount".formatted(order);
  }

  private static Map<String, Object> percent(String percent, String reason) {
    Map<String, Object> body = new HashMap<>();
    body.put("percent", percent);
    body.put("reason", reason);
    return body;
  }

  private static Map<String, Object> amount(String amount, String reason, String note) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("reason", reason);
    body.put("note", note);
    return body;
  }

  private static ResponseSpec put(ApiSession by, String path, Object body) {
    return by.send(HttpMethod.PUT, path, body, headers -> {});
  }

  private static ResponseSpec give(ApiSession by, String order, Map<String, Object> body) {
    return by.send(
        HttpMethod.PUT, path(order), body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private static ResponseSpec remove(ApiSession by, String order) {
    return by.send(
        HttpMethod.DELETE, path(order), null, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

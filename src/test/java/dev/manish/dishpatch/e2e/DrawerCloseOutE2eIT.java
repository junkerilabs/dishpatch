package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Staff move cash without a sale and count the drawer at the end of a shift (KAN-377). */
class DrawerCloseOutE2eIT extends TillE2eTest {

  @Test
  void closeOut_matchesTheSessionsOrdersAndTenders_andIsReadBackLater() {
    final String session = openDrawer(cashier, "100.00").get("id").asString();
    String refunded = takeOrder(cashier);
    payCash(cashier, refunded, "10").expectStatus().isCreated();
    payCash(cashier, takeOrder(cashier), "6.40").expectStatus().isCreated();
    refundCash(manager, refunded, "1.50").expectStatus().isCreated();
    String cancelled = takeOrder(cashier);
    move(manager, cancelled, Map.of("status", "CANCELLED")).expectStatus().isOk();
    move(cashier, "PAY_IN", "20.00", "More change", null).expectStatus().isCreated();
    move(cashier, "PAY_OUT", "15.00", "Ice", payOutApproval(cashier, "15"))
        .expectStatus()
        .isCreated();
    move(cashier, "NO_SALE", null, "Changed a bill", approval(cashier, "CASH_DRAWER"))
        .expectStatus()
        .isCreated();
    // Another till's cash is its own.
    ApiSession bar = onTill(pairTill("Bar"), STAFF_PIN);
    openDrawer(bar, "50");
    payCash(bar, takeOrder(bar), "10").expectStatus().isCreated();

    JsonNode soFar = read(manager, drawers() + "/" + session);
    // 100.00 + 12.80 in sales - 1.50 back + 20.00 in - 15.00 out.
    assertThat(soFar.get("expected").asString()).isEqualTo("116.30");
    assertThat(soFar.has("counted")).isFalse();
    refused(cashier.get(drawers() + "/" + session), 403, "DRAWER_NEEDS_MANAGER");

    JsonNode closed =
        json(
            close(cashier, session, "115.00", countApproval(cashier, "115")).expectStatus().isOk());

    assertThat(closed.get("expected").asString()).isEqualTo("116.30");
    assertThat(closed.get("counted").asString()).isEqualTo("115.00");
    assertThat(closed.get("difference").asString()).isEqualTo("-1.30");
    assertThat(closed.get("closedBy").asString()).isEqualTo(staffId.toString());
    assertThat(closed.get("approvedBy").asString()).isEqualTo(managerId.toString());
    assertThat(closed.get("openingFloat").asString()).isEqualTo("100.00");
    JsonNode cash = closed.get("tenders").get(0);
    assertThat(cash.get("type").asString()).isEqualTo("CASH");
    assertThat(cash.get("sales").asString()).isEqualTo("12.80");
    assertThat(cash.get("saleCount").asInt()).isEqualTo(2);
    assertThat(cash.get("refunds").asString()).isEqualTo("1.50");
    assertThat(cash.get("refundCount").asInt()).isEqualTo(1);
    assertThat(closed.get("paidIn").asString()).isEqualTo("20.00");
    assertThat(closed.get("paidOut").asString()).isEqualTo("15.00");
    assertThat(closed.get("noSaleCount").asInt()).isEqualTo(1);
    assertThat(closed.get("cancelledOrders").asInt()).isEqualTo(1);
    assertThat(closed.get("cancelledAmount").asString()).isEqualTo(TWO_COLAS);
    assertThat(texts(closed.get("movements"), "reason"))
        .containsExactly("More change", "Ice", "Changed a bill");

    // The next shift changes nothing about it.
    refused(payCash(cashier, takeOrder(cashier), "10"), 409, "DRAWER_NOT_OPEN");
    openDrawer(cashier, "80");
    payCash(cashier, takeOrder(cashier), "10").expectStatus().isCreated();
    assertThat(read(owner, drawers() + "/" + session)).isEqualTo(closed);
    assertThat(read(cashier, drawers() + "/" + session)).isEqualTo(closed);
    JsonNode page = read(owner, drawers()).get("content");
    assertThat(page).hasSize(3);
    assertThat(texts(page, "openingFloat")).containsExactly("80.00", "50.00", "100.00");
    assertThat(page.get(2).get("counted").asString()).isEqualTo("115.00");
    assertThat(page.get(0).has("closedAt")).isFalse();
  }

  @Test
  void aClosedDrawer_isOpenedAgainByManager_andTheFirstCountStays() {
    String session = openDrawer(cashier, "100").get("id").asString();
    assertThat(read(cashier, drawers() + "/last-closed").has("session")).isFalse();
    refused(reopen(manager, session, null), 409, "DRAWER_ALREADY_OPEN");
    payCash(cashier, takeOrder(cashier), "6.40").expectStatus().isCreated();
    close(cashier, session, "60", countApproval(cashier, "60")).expectStatus().isOk();
    JsonNode last = read(cashier, drawers() + "/last-closed").get("session");
    assertThat(last.get("id").asString()).isEqualTo(session);
    assertThat(last.get("closedBy").asString()).isEqualTo(staffId.toString());

    // Staff need a manager, once for each time.
    refused(reopen(cashier, session, null), 403, "DRAWER_NEEDS_MANAGER");
    refused(reopen(cashier, session, countApproval(cashier, "60")), 422, "APPROVAL_NOT_VALID");
    String approval = approval(cashier, "REOPEN_DRAWER");
    JsonNode open = json(reopen(cashier, session, approval).expectStatus().isOk());

    assertThat(open.get("id").asString()).isEqualTo(session);
    assertThat(open.has("closedAt")).isFalse();
    assertThat(read(cashier, drawers() + "/current").get("session").get("id").asString())
        .isEqualTo(session);
    refused(reopen(cashier, session, approval), 409, "DRAWER_ALREADY_OPEN");
    payCash(cashier, takeOrder(cashier), "10").expectStatus().isCreated();
    JsonNode closed = json(close(manager, session, "112.80", null).expectStatus().isOk());
    // The drawer is in the list once, with the last count.
    assertThat(closed.get("difference").asString()).isEqualTo("0.00");
    assertThat(closed.get("closedBy").asString()).isEqualTo(managerId.toString());
    JsonNode page = read(owner, drawers()).get("content");
    assertThat(page).hasSize(1);
    assertThat(page.get(0).get("counted").asString()).isEqualTo("112.80");
    JsonNode before = closed.get("earlierCounts");
    assertThat(before).hasSize(1);
    assertThat(before.get(0).get("counted").asString()).isEqualTo("60.00");
    assertThat(before.get(0).get("difference").asString()).isEqualTo("-46.40");
    assertThat(before.get(0).get("closedBy").asString()).isEqualTo(staffId.toString());
    assertThat(before.get(0).get("reopenedBy").asString()).isEqualTo(staffId.toString());
    assertThat(before.get(0).get("reopenApprovedBy").asString()).isEqualTo(managerId.toString());
    assertThat(before.get(0).get("reason").asString()).isEqualTo("Counted wrong");
    // Both names are there, for the count that was wrong and for the one that stands.
    assertThat(before.get(0).get("closedByName").asString()).isNotBlank();
    assertThat(closed.get("closedByName").asString())
        .isEqualTo(before.get(0).get("reopenApprovedByName").asString());
  }

  @Test
  void onlyTheLastDrawerOfThisTill_isOpenedAgain() {
    String first = openDrawer(manager, "100").get("id").asString();
    close(manager, first, "100", null).expectStatus().isOk();
    String second = openDrawer(manager, "50").get("id").asString();

    refused(reopen(manager, first, null), 409, "DRAWER_ALREADY_OPEN");
    close(manager, second, "50", null).expectStatus().isOk();
    refused(reopen(manager, first, null), 422, "DRAWER_NOT_LAST");
    refused(reopen(cashier(pairTill("Bar")), second, null), 404, "NOT_FOUND");
    // Two taps at once open it one time.
    reopen(manager, second, null).expectStatus().isOk();
    refused(reopen(manager, second, null), 409, "DRAWER_ALREADY_OPEN");
  }

  private ApiSession cashier(Till till) {
    return onTill(till, STAFF_PIN);
  }

  private ResponseSpec reopen(ApiSession who, String session, String approval) {
    Map<String, Object> body = new HashMap<>(Map.of("reason", "Counted wrong"));
    if (approval != null) {
      body.put("approvalId", approval);
    }
    return who.post(drawers() + "/" + session + "/reopen", body);
  }

  @Test
  void takingCashOut_noSale_andClosing_needManager_andTheAuditLogNamesBoth() {
    String session = openDrawer(cashier, "100").get("id").asString();

    refused(move(cashier, "PAY_OUT", "5", "Ice", null), 403, "DRAWER_NEEDS_MANAGER");
    refused(move(cashier, "NO_SALE", null, "Change", null), 403, "DRAWER_NEEDS_MANAGER");
    refused(close(cashier, session, "100", null), 403, "DRAWER_NEEDS_MANAGER");
    // An approval is for the amount the manager saw, and for nothing without one.
    String approval = payOutApproval(cashier, "5");
    refused(move(cashier, "PAY_OUT", "50", "Ice", approval), 422, "APPROVAL_NOT_VALID");
    refused(move(cashier, "NO_SALE", null, "Change", approval), 422, "APPROVAL_NOT_VALID");
    refused(close(cashier, session, "5", approval), 422, "APPROVAL_NOT_VALID");
    String count = countApproval(cashier, "5");
    refused(move(cashier, "PAY_OUT", "5", "Ice", count), 422, "APPROVAL_NOT_VALID");
    refused(close(cashier, session, "50", count), 422, "APPROVAL_NOT_VALID");
    String noAmount = approval(cashier, "CASH_DRAWER");
    refused(move(cashier, "PAY_OUT", "5", "Ice", noAmount), 422, "APPROVAL_NOT_VALID");
    refused(close(cashier, session, "0", noAmount), 422, "APPROVAL_NOT_VALID");
    JsonNode out = json(move(cashier, "PAY_OUT", "5", "Ice", approval).expectStatus().isCreated());
    assertThat(out.get("approvedBy").asString()).isEqualTo(managerId.toString());
    refused(move(cashier, "PAY_OUT", "5", "Ice", approval), 422, "APPROVAL_NOT_VALID");
    refused(
        close(cashier, session, "95", approval(cashier, "DISCOUNT", Map.of("amount", "95"))),
        422,
        "APPROVAL_NOT_VALID");
    // A manager on the till needs nobody else.
    JsonNode none = json(move(manager, "NO_SALE", null, "Look", null).expectStatus().isCreated());
    assertThat(none.has("approvedBy")).isFalse();
    close(cashier, session, "95", countApproval(cashier, "95")).expectStatus().isOk();

    for (String action : List.of("CASH_DRAWER_PAY_OUT", "CASH_DRAWER_CLOSED")) {
      JsonNode event = read(owner, "/api/v1/audit-events?action=" + action).get("content").get(0);
      assertThat(event.get("actorId").asString()).isEqualTo(staffId.toString());
      assertThat(event.get("targetId").asString()).isEqualTo(session);
      assertThat(event.get("deviceId").asString()).isEqualTo(till.id().toString());
      assertThat(detail(action)).contains("USD, approved by user %s".formatted(managerId));
    }
    JsonNode approved =
        read(owner, "/api/v1/audit-events?action=ACTION_APPROVED").get("content").get(0);
    assertThat(approved.get("actorId").asString()).isEqualTo(managerId.toString());
    assertThat(approved.get("targetId").asString()).isEqualTo(staffId.toString());
    assertThat(read(owner, "/api/v1/audit-events?action=CASH_DRAWER_NO_SALE").get("content"))
        .hasSize(1);
  }

  @Test
  void movement_isRecordedOnce_andOnlyWhatTheDrawerHoldsComesOut() {
    refused(move(cashier, "PAY_IN", "5", "Change", null), 409, "DRAWER_NOT_OPEN");
    final String session = openDrawer(manager, "10").get("id").asString();
    String path = drawers() + "/current/movements";
    Map<String, Object> payIn = Map.of("kind", "PAY_IN", "amount", "5.00", "reason", "Change");

    JsonNode first = json(withKey(cashier, path, "m-1", payIn).expectStatus().isCreated());
    JsonNode again =
        json(
            withKey(cashier, path, "m-1", payIn)
                .expectStatus()
                .isCreated()
                .expectHeader()
                .valueEquals(IdempotentResponse.REPLAYED_HEADER, "true"));

    assertThat(again).isEqualTo(first);
    refused(move(manager, "PAY_OUT", "15.01", "Safe", null), 422, "DRAWER_TOO_LITTLE_CASH");
    move(manager, "PAY_OUT", "15.00", "Safe", null).expectStatus().isCreated();
    for (ResponseSpec invalid :
        List.of(
            move(cashier, "PAY_IN", null, "Change", null),
            move(cashier, "PAY_IN", "0", "Change", null),
            move(cashier, "PAY_IN", "5", " ", null),
            move(cashier, "NO_SALE", "5", "Change", null))) {
      refused(invalid, 400, "VALIDATION_FAILED");
    }
    JsonNode report = read(manager, drawers() + "/" + session);
    assertThat(report.get("expected").asString()).isEqualTo("0.00");
    assertThat(report.get("movements")).hasSize(2);
  }

  /** A till that broke still has its cash counted, by a manager or an owner without it. */
  @Test
  void managersCloseAnyDrawerOfTheirLocation_staffOnlyTheirTills() {
    String session = openDrawer(cashier, "10").get("id").asString();
    ApiSession bar = onTill(pairTill("Bar"), STAFF_PIN);

    refused(close(bar, session, "10", countApproval(bar, "10")), 404, "NOT_FOUND");
    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, till.id()),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    JsonNode closed = json(close(owner, session, "10", null).expectStatus().isOk());
    assertThat(closed.has("approvedBy")).isFalse();
    assertThat(closed.get("difference").asString()).isEqualTo("0.00");
    refused(close(owner, session, "10", null), 409, "DRAWER_NOT_OPEN");

    String elsewhere =
        "/api/v1/locations/%s/drawer-sessions/%s".formatted(saveLocation("second"), session);
    owner.get(elsewhere).expectStatus().isNotFound();
    var other = newTenant();
    String email = newEmail();
    saveUser(other, email, Role.OWNER);
    ApiSession stranger = browser(other);
    stranger.signIn(email, PASSWORD);
    stranger.get(drawers() + "/" + session).expectStatus().isNotFound();
    stranger.get(drawers()).expectStatus().isNotFound();
  }

  /** Whichever comes first, the count and the cash agree. */
  @RepeatedTest(3)
  void payingWhileTheDrawerIsCounted_isInTheCountOrRefused() {
    String session = openDrawer(cashier, "0").get("id").asString();
    String order = takeOrder(cashier);

    CompletableFuture<Integer> paid =
        CompletableFuture.supplyAsync(
            () -> payCash(cashier, order, "20").returnResult().getStatus().value());
    CompletableFuture<JsonNode> closed =
        CompletableFuture.supplyAsync(
            () -> json(close(manager, session, "0", null).expectStatus().isOk()));

    assertThat(closed.join().get("expected").asString())
        .isEqualTo(paid.join() == 201 ? TWO_COLAS : "0.00");
  }

  @Test
  void closeOut_printsForManagersAndWhoeverClosedIt() {
    String session = openDrawer(cashier, "10").get("id").asString();
    String jobs = "%s/%s/print-jobs".formatted(drawers(), session);

    refused(cashier.post(jobs, null), 403, "DRAWER_NEEDS_MANAGER");
    refused(manager.post(jobs, null), 409, "NO_PRINTER_FOR_DOCUMENT");
    UUID printer = savePrinter();
    manager.post(jobs, null).expectStatus().isAccepted();
    close(cashier, session, "10", countApproval(cashier, "10")).expectStatus().isOk();
    cashier.post(jobs, null).expectStatus().isAccepted();
    owner
        .post("%s/%s/print-jobs".formatted(drawers(), UUID.randomUUID()), null)
        .expectStatus()
        .isNotFound();

    String drawer = "/api/v1/locations/%s/printers/%s/drawer".formatted(location, printer);
    JsonNode connected =
        json(put(owner, drawer, Map.of("deviceId", till.id())).expectStatus().isOk());
    assertThat(connected.get("drawerDeviceId").asString()).isEqualTo(till.id().toString());
    // Opening the drawer now asks the printer for it, and works whether or not the printer does.
    openDrawer(cashier, "10");
    put(owner, drawer, Map.of("deviceId", UUID.randomUUID())).expectStatus().isNotFound();
    assertThat(json(put(owner, drawer, Map.of()).expectStatus().isOk()).has("drawerDeviceId"))
        .isFalse();
  }

  private String payOutApproval(ApiSession asking, String amount) {
    return approval(asking, "CASH_DRAWER", Map.of("amount", amount));
  }

  private String countApproval(ApiSession asking, String counted) {
    return approval(asking, "CLOSE_DRAWER", Map.of("amount", counted));
  }

  /** What platform operators read next to an event of this restaurant. */
  private String detail(String action) {
    return schemaOwner
        .jdbc()
        .sql("select detail from audit_events where tenant_id = :tenantId and action = :action")
        .param("tenantId", tenant.getId())
        .param("action", action)
        .query(String.class)
        .single();
  }

  private UUID savePrinter() {
    UUID id = UUID.randomUUID();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at)
            values (:id, :tenantId, :locationId, :cpuId, 'Counter', 'RECEIPT', now())
            """)
        .param("id", id)
        .param("tenantId", tenant.getId())
        .param("locationId", location)
        .param("cpuId", id.toString().substring(24))
        .update();
    return id;
  }

  private static ResponseSpec put(ApiSession by, String path, Object body) {
    return by.send(HttpMethod.PUT, path, body, headers -> {});
  }

  private ResponseSpec move(
      ApiSession by, String kind, String amount, String reason, String approval) {
    Map<String, Object> body = new HashMap<>(Map.of("kind", kind, "reason", reason));
    body.put("amount", amount);
    body.put("approvalId", approval);
    return withKey(by, drawers() + "/current/movements", body);
  }

  private ResponseSpec close(ApiSession by, String session, String counted, String approval) {
    Map<String, Object> body = new HashMap<>(Map.of("counted", counted));
    body.put("approvalId", approval);
    return by.post("%s/%s/close".formatted(drawers(), session), body);
  }

  private static List<String> texts(JsonNode rows, String field) {
    return StreamSupport.stream(rows.spliterator(), false)
        .map(row -> row.get(field).asString())
        .toList();
  }
}

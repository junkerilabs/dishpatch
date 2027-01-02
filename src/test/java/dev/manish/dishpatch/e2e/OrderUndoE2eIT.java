package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Someone taps ready or served on the wrong order, and takes it back. */
class OrderUndoE2eIT extends TillE2eTest {

  @Test
  void servedAndReadyByMistake_goBackStepByStep_andThePaymentStays() {
    openDrawer(cashier, "0");
    String order = takeOrder(cashier);
    payCash(cashier, order, "10").expectStatus().isCreated();
    move(cashier, order, Map.of("status", "READY")).expectStatus().isOk();
    move(cashier, order, Map.of("status", "SERVED")).expectStatus().isOk();
    assertThat(inTheKitchen()).isEmpty();

    JsonNode ready = json(undo(cashier, order).expectStatus().isOk());

    assertThat(ready.get("status").asString()).isEqualTo("READY");
    assertThat(ready.get("payment").asString()).isEqualTo("PAID");
    JsonNode last = ready.get("history").get(ready.get("history").size() - 1);
    assertThat(last.get("from").asString()).isEqualTo("SERVED");
    assertThat(last.get("to").asString()).isEqualTo("READY");
    assertThat(last.get("changedBy").asString()).isEqualTo(staffId.toString());
    assertThat(last.get("reason").asString()).isEqualTo("Taken back.");
    assertThat(inTheKitchen()).isEmpty();

    // Ready was a tap too soon as well, so the kitchen has it again.
    JsonNode accepted = json(undo(cashier, order).expectStatus().isOk());
    assertThat(accepted.get("status").asString()).isEqualTo("CONFIRMED");
    assertThat(inTheKitchen()).containsExactly(order);

    refused(undo(cashier, order), 422, "ORDER_STATUS_NOT_ALLOWED");
    // It goes on from there as if nothing had happened.
    move(cashier, order, Map.of("status", "READY")).expectStatus().isOk();
    move(cashier, order, Map.of("status", "SERVED")).expectStatus().isOk();
    assertThat(json(undo(manager, order).expectStatus().isOk()).get("status").asString())
        .isEqualTo("READY");
  }

  @Test
  void orderTheKitchenMadeReady_isNotReadyAtTheTill_onceItsTicketIsBack() {
    String order = takeOrder(cashier);
    String ticket = "/api/v1/locations/%s/kitchen-tickets/%s/".formatted(location, order);
    cashier.post(ticket + "start", Map.of()).expectStatus().isOk();
    cashier.post(ticket + "bump", Map.of()).expectStatus().isOk();
    assertThat(statusOf(order)).isEqualTo("READY");

    cashier.post(ticket + "recall", Map.of()).expectStatus().isOk();

    assertThat(statusOf(order)).isEqualTo("PREPARING");
    assertThat(inTheKitchen()).containsExactly(order);
  }

  /** Where there is no till the handover is all that says the guest paid. */
  @Test
  void handoverThatRecordedThePayment_isTakenBackByManagers_andIsUnpaidAgain() {
    String order = takeOrder(owner);
    move(owner, order, Map.of("status", "SERVED")).expectStatus().isOk();
    assertThat(read(owner, "/api/v1/orders/" + order).get("payment").asString()).isEqualTo("PAID");

    refused(undo(cashier, order), 403, "ORDER_UNDO_NEEDS_MANAGER");
    JsonNode back = json(undo(manager, order).expectStatus().isOk());

    assertThat(back.get("status").asString()).isEqualTo("CONFIRMED");
    assertThat(back.get("payment").asString()).isEqualTo("CASH_DUE");
  }

  @Test
  void orderHandedOverOnce_isCancelledOnlyByManagers_whoSayWhy() {
    String order = takeOrder(owner);
    move(owner, order, Map.of("status", "SERVED")).expectStatus().isOk();
    undo(manager, order).expectStatus().isOk();

    // Unpaid and not taken at a till, staff would cancel it themselves had it never been served.
    refused(
        move(cashier, order, Map.of("status", "CANCELLED", "reason", "Wrong table")),
        403,
        "ORDER_CANCEL_NEEDS_MANAGER");
    refused(move(manager, order, Map.of("status", "CANCELLED")), 422, "ORDER_CANCEL_NEEDS_REASON");
    move(manager, order, Map.of("status", "CANCELLED", "reason", "Served to the wrong table"))
        .expectStatus()
        .isOk();

    assertThat(statusOf(order)).isEqualTo("CANCELLED");
    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    """
                    select detail from audit_events
                     where action = 'ORDER_CANCELLED_AFTER_HANDOVER' and target_id = :order
                    """)
                .param("order", order)
                .query(String.class)
                .list())
        .containsExactly("Served to the wrong table");
  }

  @Test
  void cancelledOrder_andOneOfYesterday_stayAsTheyAre() {
    String cancelled = takeOrder(owner);
    move(owner, cancelled, Map.of("status", "CANCELLED")).expectStatus().isOk();
    refused(undo(owner, cancelled), 422, "ORDER_STATUS_NOT_ALLOWED");

    String old = takeOrder(owner);
    move(owner, old, Map.of("status", "READY")).expectStatus().isOk();
    schemaOwner
        .jdbc()
        .sql(
            """
            update order_status_history set changed_at = now() - cast(:ago as interval)
             where order_id = :order
            """)
        .param("ago", Duration.ofHours(25).toString())
        .param("order", UUID.fromString(old))
        .update();
    refused(undo(owner, old), 422, "ORDER_STATUS_NOT_ALLOWED");
  }

  @Test
  void undo_needsTheVersionThatWasRead_andSomeoneWhoWorksThere() {
    String order = takeOrder(cashier);
    final String before = etag(cashier, order);
    move(cashier, order, Map.of("status", "READY")).expectStatus().isOk();

    refused(undo(cashier, order, before), 412, "PRECONDITION_FAILED");
    cashier.send(HttpMethod.POST, path(order), null, headers -> {}).expectStatus().isEqualTo(428);
    UUID elsewhere = saveLocation("elsewhere");
    refused(undo(staffAt(elsewhere), order), 404, "ORDER_NOT_FOUND");
    assertThat(statusOf(order)).isEqualTo("READY");
  }

  private ApiSession staffAt(UUID where) {
    String email = newEmail();
    TestStaff.assign(
        schemaOwner.jdbc(), tenant.getId(), saveUser(tenant, email, Role.STAFF).getId(), where);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static String etag(ApiSession by, String order) {
    return by.get("/api/v1/orders/%s".formatted(order))
        .returnResult(String.class)
        .getResponseHeaders()
        .getETag();
  }

  private static ResponseSpec undo(ApiSession by, String order) {
    return undo(by, order, "*");
  }

  private static ResponseSpec undo(ApiSession by, String order, String version) {
    return by.send(
        HttpMethod.POST, path(order), null, headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static String path(String order) {
    return "/api/v1/orders/%s/status/undo".formatted(order);
  }

  private String statusOf(String order) {
    return read(cashier, "/api/v1/orders/" + order).get("status").asString();
  }

  private List<String> inTheKitchen() {
    return read(cashier, "/api/v1/locations/%s/kitchen-tickets".formatted(location))
        .valueStream()
        .map(ticket -> ticket.get("orderId").asString())
        .toList();
  }
}

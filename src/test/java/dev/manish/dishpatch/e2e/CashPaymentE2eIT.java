package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Staff take cash for an order at a paired till, now or later, and give it back (KAN-375). */
class CashPaymentE2eIT extends TillE2eTest {

  @Test
  void heldOrder_isFoundAndPaidInCash_andSaysHow() {
    final String session = openDrawer(cashier, "100.00").get("id").asString();
    String order = takeOrder(cashier);
    assertThat(unpaid(cashier)).containsExactly(order);

    JsonNode paid = json(payCash(cashier, order, "10").expectStatus().isCreated());

    assertThat(paid.get("amount").asString()).isEqualTo(TWO_COLAS);
    assertThat(paid.get("change").asString()).isEqualTo("3.60");
    assertThat(unpaid(cashier)).isEmpty();
    JsonNode after = order(cashier, order);
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CASH_AT_TILL");
    assertThat(after.get("totals").get("serviceFee").asString()).isEqualTo("0.00");
    JsonNode tender = after.get("tenders").get(0);
    assertThat(tender.get("kind").asString()).isEqualTo("PAYMENT");
    assertThat(tender.get("type").asString()).isEqualTo("CASH");
    assertThat(tender.get("amount").asString()).isEqualTo(TWO_COLAS);
    assertThat(tender.get("given").asString()).isEqualTo("10.00");
    assertThat(tender.get("change").asString()).isEqualTo("3.60");
    assertThat(tender.get("staffId").asString()).isEqualTo(staffId.toString());
    assertThat(tender.get("deviceId").asString()).isEqualTo(till.id().toString());
    assertThat(tender.get("drawerSessionId").asString()).isEqualTo(session);
    // The orders it lists, counted.
    assertThat(read(cashier, "/api/v1/orders/status-counts?unpaid=true").toString())
        .doesNotContain("1");
  }

  @Test
  void retry_getsTheFirstAnswer_andSecondPaymentIsRefused() {
    openDrawer(cashier, "0");
    String order = takeOrder(cashier);
    String path = "/api/v1/orders/%s/cash-payments".formatted(order);
    Map<String, String> cash = Map.of("given", "6.40");

    JsonNode first = json(withKey(cashier, path, "k-1", cash).expectStatus().isCreated());
    JsonNode again =
        json(
            withKey(cashier, path, "k-1", cash)
                .expectStatus()
                .isCreated()
                .expectHeader()
                .valueEquals(IdempotentResponse.REPLAYED_HEADER, "true"));

    assertThat(again.get("id")).isEqualTo(first.get("id"));
    refused(withKey(cashier, path, "k-2", cash), 409, "ORDER_ALREADY_PAID");
    assertThat(order(cashier, order).get("tenders")).hasSize(1);
  }

  /** Two people on one till, and one on another, at the same moment. */
  @RepeatedTest(3)
  void payingAtTheSameMoment_paysOnce() {
    Till second = pairTill("Bar");
    ApiSession bar = onTill(second, STAFF_PIN);
    openDrawer(cashier, "0");
    openDrawer(bar, "0");
    String order = takeOrder(cashier);

    List<CompletableFuture<Integer>> answers =
        Stream.of(cashier, manager, bar)
            .map(on ->
                CompletableFuture.supplyAsync(
                    () -> payCash(on, order, "20").returnResult().getStatus().value()))
            .toList();

    assertThat(answers.stream().map(CompletableFuture::join))
        .containsExactlyInAnyOrder(201, 409, 409);
    assertThat(order(cashier, order).get("tenders")).hasSize(1);
  }

  @Test
  void cash_needsAnOpenDrawer_andEnoughOfIt() {
    String order = takeOrder(cashier);

    refused(payCash(cashier, order, "10"), 409, "DRAWER_NOT_OPEN");
    openDrawer(cashier, "0");
    refused(payCash(cashier, order, "6.39"), 422, "CASH_TOO_LITTLE");
    refused(payCash(cashier, UUID.randomUUID().toString(), "10"), 404, "ORDER_NOT_FOUND");
    payCash(cashier, order, "-1").expectStatus().isBadRequest();
    // Signed in with a password, nobody has a drawer in front of them.
    payCash(owner, order, "10").expectStatus().isForbidden();
    payCash(cashier, order, "6.40").expectStatus().isCreated();
  }

  @Test
  void drawer_opensOnceOnEachTill() {
    cashier.get(drawers() + "/current").expectStatus().isEqualTo(409);
    JsonNode opened = openDrawer(cashier, "75.50");

    refused(manager.post(drawers(), Map.of("openingFloat", "20")), 409, "DRAWER_ALREADY_OPEN");
    JsonNode current = read(manager, drawers() + "/current");
    assertThat(current).isEqualTo(opened);
    assertThat(current.get("openingFloat").asString()).isEqualTo("75.50");
    assertThat(current.get("openedBy").asString()).isEqualTo(staffId.toString());
    openDrawer(onTill(pairTill("Bar"), STAFF_PIN), "20");
  }

  /**
   * Once a location takes its orders at a till the guest pays there first, whoever hands the order
   * over and wherever they do it. Before that, staff take the cash as they hand it over.
   */
  @Test
  void unpaidOrder_isNotHandedOver_whereTheLocationHasTill() {
    openDrawer(cashier, "0");
    String beforeTheTill = takeOrder(owner);
    move(owner, beforeTheTill, Map.of("status", "SERVED")).expectStatus().isOk();
    assertThat(order(owner, beforeTheTill).get("paymentMethod").asString())
        .isEqualTo("CASH_ON_PICKUP");
    refused(payCash(cashier, beforeTheTill, "10"), 409, "ORDER_ALREADY_PAID");
    String order = takeOrder(cashier);
    Map<String, Object> served = Map.of("status", "SERVED");

    refused(move(cashier, order, served), 422, "ORDER_NOT_PAID");
    refused(move(owner, order, served), 422, "ORDER_NOT_PAID");
    payCash(cashier, order, "10").expectStatus().isCreated();
    move(cashier, order, served).expectStatus().isOk();

    String notOnTheTill = takeOrder(owner);
    refused(move(owner, notOnTheTill, served), 422, "ORDER_NOT_PAID");
    assertThat(order(owner, notOnTheTill).get("payment").asString()).isEqualTo("CASH_DUE");
    payCash(cashier, notOnTheTill, "10").expectStatus().isCreated();
    move(owner, notOnTheTill, served).expectStatus().isOk();
  }

  @Test
  void refund_isManagers_withinTheirLimit_andSettlesAtOnce() {
    final String session = openDrawer(cashier, "50").get("id").asString();
    String order = takeOrder(cashier);
    payCash(cashier, order, "6.40").expectStatus().isCreated();

    refundCash(cashier, order, "1.50").expectStatus().isForbidden();
    JsonNode refund = json(refundCash(manager, order, "1.50").expectStatus().isCreated());
    assertThat(refund.get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(refund.get("drawerSessionId").asString()).isEqualTo(session);
    // The test limit is 2.00 on one order, whoever's drawer it is.
    refused(refundCash(manager, order, "1.00"), 403, "REFUND_NEEDS_OWNER");
    // Cash never goes back through the card provider.
    refused(
        withKey(
            owner,
            "/api/v1/orders/%s/refunds".formatted(order),
            Map.of("kind", "FULL", "reason", "Cold food")),
        422,
        "REFUND_NOT_REFUNDABLE");

    JsonNode after = order(manager, order);
    assertThat(after.get("payment").asString()).isEqualTo("PARTIALLY_REFUNDED");
    assertThat(after.get("totals").get("refunded").asString()).isEqualTo("1.50");
    JsonNode tender = after.get("tenders").get(1);
    assertThat(tender.get("kind").asString()).isEqualTo("REFUND");
    assertThat(tender.get("staffId").asString()).isEqualTo(managerId.toString());
    JsonNode summary = read(manager, "/api/v1/orders/%s/refunds".formatted(order));
    assertThat(summary.get("remaining").asString()).isEqualTo("4.90");
    JsonNode split = read(owner, "/api/v1/orders/%s/fee-split".formatted(order));
    assertThat(split.get("processingFeeEstimated").asBoolean()).isFalse();
    assertThat(split.get("restaurantReceives").asString()).isEqualTo(TWO_COLAS);
  }

  @Test
  void paidOrder_isCancelledOnlyOnceItsCashWentBack() {
    personWithPin(Role.OWNER, "7306");
    final ApiSession ownerOnTill = onTill(till, "7306");
    openDrawer(cashier, "50");
    String order = takeOrder(cashier);
    payCash(cashier, order, "6.40").expectStatus().isCreated();
    Map<String, Object> cancelled = Map.of("status", "CANCELLED", "reason", "Changed their mind");

    refused(move(manager, order, cancelled), 422, "ORDER_CASH_NOT_RETURNED");
    refundCash(ownerOnTill, order, "6.40").expectStatus().isCreated();
    move(manager, order, cancelled).expectStatus().isOk();

    assertThat(order(manager, order).get("payment").asString()).isEqualTo("REFUNDED");
    refused(payCash(cashier, order, "10"), 409, "ORDER_ALREADY_PAID");
  }

  @Test
  void cancelledOrder_takesNoCash() {
    openDrawer(cashier, "0");
    String order = takeOrder(cashier);
    move(manager, order, Map.of("status", "CANCELLED")).expectStatus().isOk();

    refused(payCash(cashier, order, "10"), 422, "CASH_NOT_TAKEN");
    assertThat(unpaid(cashier)).isEmpty();
  }

  private static List<String> unpaid(ApiSession by) {
    return read(by, "/api/v1/orders?unpaid=true")
        .get("orders")
        .valueStream()
        .map(order -> order.get("id").asString())
        .toList();
  }
}

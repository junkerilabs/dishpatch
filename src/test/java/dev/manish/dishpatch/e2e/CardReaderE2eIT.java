package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.payment.application.ReaderPayments;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * A guest's card on a reader at the till (KAN-374), against a stand-in that behaves as Stripe's own
 * simulated reader does: approved, declined, cancelled by the guest or by staff, a reader that is
 * offline or restarts, a guest who walks away, one press sent twice, refunds, and a till or server
 * that stops halfway. However it goes, the card is charged once at most.
 */
class CardReaderE2eIT extends TillE2eTest {

  private static final String OWNER_PIN = "7306";

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private SimulatedTerminal terminal;
  @Autowired private ReaderPayments readerPayments;

  private ApiSession boss;
  private String reader;

  @BeforeEach
  void pairReader() {
    personWithPin(Role.OWNER, OWNER_PIN);
    boss = onTill(till, OWNER_PIN);
    stripeAccounts.connect(tenant, location, true);
    terminal.standIn(stripeApi, StripeStub.accountId(location));
    reader = addReader("Front counter");
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void approvedCard_paysTheOrder_withTheTipOnTheReader() {
    String order = takeOrder(cashier);

    JsonNode started = start(order, true);

    assertThat(started.get("state").asString()).isEqualTo("WAITING");
    assertThat(started.get("amount").asString()).isEqualTo(TWO_COLAS);
    Map<String, Object> asked = terminal.payment(terminal.newest());
    assertThat(asked).containsEntry("amount", 640).containsEntry("types", "card_present");
    // No platform fee at the till yet (KAN-378).
    assertThat(asked).containsEntry("fee", "");
    assertThat(order(cashier, order).get("payment").asString()).isEqualTo("CASH_DUE");

    terminal.tap(reader, 100);
    JsonNode paid = look(order, started);

    assertThat(paid.get("state").asString()).isEqualTo("APPROVED");
    assertThat(paid.get("amount").asString()).isEqualTo("7.40");
    assertThat(paid.get("tip").asString()).isEqualTo("1.00");
    assertThat(paid.get("due").asString()).isEqualTo("0.00");
    // The receipt that prints now names the card and its chip, as the card networks want.
    assertThat(paid.get("card").asString()).isEqualTo("Visa 4242");
    JsonNode after = order(cashier, order);
    assertThat(after.get("tenders").get(0).get("reference").asString()).isEqualTo("Visa 4242");
    assertThat(after.get("tenders").get(0).get("cardApplication").asString())
        .isEqualTo("Visa Credit, AID A0000000031010");
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CARD_AT_TILL");
    assertThat(after.get("totals").get("total").asString()).isEqualTo("7.40");
    assertThat(after.get("totals").get("tip").asString()).isEqualTo("1.00");
    assertThat(after.get("tenders").get(0).get("type").asString()).isEqualTo("CARD_READER");
    // Stripe's event brings the same news later, and the one about the charge names the card.
    event(terminal.event(terminal.newest()));
    event(
        """
        {"id":"evt_card_%s","object":"event","type":"charge.succeeded","created":1800000001,\
        "data":{"object":{"id":"ch_%s","object":"charge","payment_intent":"%s","amount":740,\
        "currency":"usd","payment_method_details":{"type":"card_present",\
        "card_present":{"brand":"visa","last4":"4242"}}}}}\
        """
            .formatted(UUID.randomUUID(), UUID.randomUUID(), terminal.newest()));
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            assertThat(order(cashier, order).get("tenders").get(0).path("reference").asString(""))
                .isEqualTo("Visa 4242"));
    assertThat(order(cashier, order).get("totals").get("total").asString()).isEqualTo("7.40");
    move(cashier, order, Map.of("status", "SERVED")).expectStatus().isOk();
  }

  @Test
  void stripesEvent_paysTheOrder_whenTheTillIsGone() {
    String order = takeOrder(cashier);
    final JsonNode started = start(order, true);

    terminal.tap(reader, 150);
    event(terminal.event(terminal.newest()));

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> assertThat(order(cashier, order).get("payment").asString()).isEqualTo("PAID"));
    // The till is back: the order waits for nothing, and the payment says how it went.
    assertThat(waiting(order)).isEmpty();
    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
    JsonNode tender = order(cashier, order).get("tenders").get(0);
    assertThat(tender.get("amount").asString()).isEqualTo("7.90");
    assertThat(tender.get("tip").asString()).isEqualTo("1.50");
  }

  @Test
  void declinedCard_chargesNothing_andTheSamePaymentTakesAnotherCard() {
    String order = takeOrder(cashier);
    JsonNode started = start(order, false);

    terminal.declined(reader);
    JsonNode declined = look(order, started);

    assertThat(declined.get("state").asString()).isEqualTo("DECLINED");
    assertThat(declined.get("message").asString()).isEqualTo("Your card was declined.");
    assertThat(declined.get("due").asString()).isEqualTo(TWO_COLAS);
    final String intent = terminal.newest();
    JsonNode again = again(order, started);
    assertThat(again.get("state").asString()).isEqualTo("WAITING");
    // Pressed twice: the reader goes on asking.
    assertThat(again(order, started).get("state").asString()).isEqualTo("WAITING");
    terminal.tap(reader, 0);
    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
    assertThat(terminal.newest()).isEqualTo(intent);
    assertThat(terminal.charged()).hasSize(1);
    assertThat(again(order, started).get("state").asString()).isEqualTo("APPROVED");
  }

  @Test
  void guestWhoPressesCancel_orWalksAway_paysAnotherWay() {
    openDrawer(cashier, "50.00");
    String order = takeOrder(cashier);
    final JsonNode started = start(order, false);
    // The card first: nobody pays twice by paying in cash meanwhile.
    refused(payCash(cashier, order, "10"), 409, "PAYMENT_IN_PROGRESS");
    refused(
        withKey(cashier, "/api/v1/orders/%s/card-machine-payments".formatted(order), Map.of()),
        409,
        "PAYMENT_IN_PROGRESS");
    refused(
        withKey(
            cashier,
            "/api/v1/orders/%s/till-payments".formatted(order),
            Map.of("way", "CASH", "due", TWO_COLAS)),
        409,
        "PAYMENT_IN_PROGRESS");

    terminal.guestCancels(reader);
    assertThat(look(order, started).get("state").asString()).isEqualTo("GUEST_CANCELLED");
    JsonNode ended = cancel(order, started);

    assertThat(ended.get("state").asString()).isEqualTo("CANCELLED");
    assertThat(terminal.payment(terminal.newest())).containsEntry("status", "canceled");

    // Walked away: staff end it while the reader still asks, and the reader is free again.
    JsonNode second = start(order, false);
    assertThat(cancel(order, second).get("state").asString()).isEqualTo("CANCELLED");
    assertThat(cancel(order, second).get("state").asString()).isEqualTo("CANCELLED");
    payCash(cashier, order, "10").expectStatus().isCreated();
    assertThat(terminal.charged()).isEmpty();
    assertThat(order(cashier, order).get("tenders")).hasSize(1);
  }

  @Test
  void cancelAfterTheTap_keepsThePayment() {
    String order = takeOrder(cashier);
    JsonNode started = start(order, false);
    terminal.tap(reader, 0);

    JsonNode answer = cancel(order, started);

    assertThat(answer.get("state").asString()).isEqualTo("APPROVED");
    assertThat(order(cashier, order).get("payment").asString()).isEqualTo("PAID");
  }

  @Test
  void offlineReader_startsNothing_andOneThatDropsOutCanBeAskedAgain() {
    String order = takeOrder(cashier);
    terminal.online(reader, false);

    refused(startRaw(order, key(), false), 409, "CARD_READER_OFFLINE");
    assertThat(waiting(order)).isEmpty();
    assertThat(readers().get(0).get("online").asBoolean()).isFalse();

    terminal.online(reader, true);
    JsonNode started = start(order, false);
    terminal.online(reader, false);
    assertThat(look(order, started).get("state").asString()).isEqualTo("READER_OFFLINE");
    refused(
        cashier.post(path(order, started) + "/again", Map.of("askTip", false)),
        409,
        "CARD_READER_OFFLINE");
    // It was restarted: nothing of the payment is on its screen.
    terminal.restarted(reader);
    terminal.online(reader, true);
    assertThat(look(order, started).get("state").asString()).isEqualTo("NOT_ON_READER");
    assertThat(again(order, started).get("state").asString()).isEqualTo("WAITING");
    terminal.tap(reader, 0);
    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
    assertThat(terminal.charged()).hasSize(1);
  }

  @Test
  void readerThatGotTheQuestion_butWhoseAnswerWasLost_stillWaits() {
    String order = takeOrder(cashier);
    terminal.answersNoMore(true);

    JsonNode started = start(order, false);

    assertThat(started.get("state").asString()).isEqualTo("WAITING");
    terminal.tap(reader, 0);
    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
  }

  @RepeatedTest(3)
  void onePressSentTwice_orTwoTills_chargeOnce() {
    String order = takeOrder(cashier);
    String key = key();
    ApiSession other = onTill(till, MANAGER_PIN);

    List<Integer> answers =
        Stream.of(cashier, cashier, other)
            .map(by ->
                CompletableFuture.supplyAsync(() ->
                    startRaw(by, order, by == other ? key() : key, ask(false))
                        .expectBody()
                        .returnResult()
                        .getStatus()
                        .value()))
            .toList()
            .stream()
            .map(CompletableFuture::join)
            .toList();

    assertThat(answers).contains(201).allMatch(status -> status == 201 || status == 409);
    assertThat(waiting(order)).hasSize(1);
    // Sent once more after the answer got lost.
    String waiting = waiting(order).get(0).get("id").asString();
    terminal.tap(reader, 0);
    JsonNode paid = read(cashier, "/api/v1/orders/%s/reader-payments/%s".formatted(order, waiting));
    assertThat(paid.get("state").asString()).isEqualTo("APPROVED");
    assertThat(terminal.charged()).hasSize(1);
    refused(startRaw(order, key(), false), 409, "ORDER_ALREADY_PAID");
  }

  @Test
  void samePressAfterRestart_findsItsPayment() {
    String order = takeOrder(cashier);
    String key = key();
    JsonNode first = json(startRaw(order, key, false).expectStatus().isCreated());
    terminal.tap(reader, 0);

    JsonNode second = json(startRaw(order, key, false).expectStatus().isCreated());

    assertThat(second.get("id")).isEqualTo(first.get("id"));
    assertThat(second.get("state").asString()).isEqualTo("APPROVED");
    assertThat(terminal.charged()).hasSize(1);
  }

  @Test
  void readerTakesPaymentsOneByOne() {
    String order = takeOrder(cashier);
    String other = takeOrder(cashier);
    final JsonNode started = start(order, false);

    refused(startRaw(other, key(), false), 409, "CARD_READER_BUSY");
    refused(remove(reader), 409, "CARD_READER_BUSY");

    terminal.tap(reader, 0);
    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
    // The payment that came too late was ended at Stripe as well.
    assertThat(terminal.payment(terminal.newest())).containsEntry("status", "canceled");
    assertThat(start(other, false).get("state").asString()).isEqualTo("WAITING");
  }

  @Test
  void forgottenPayment_isEnded_andOneWhoseNewsGotLostPaysItsOrder() {
    String forgotten = takeOrder(cashier);
    start(forgotten, false);
    assertThat(endForgotten()).isZero();
    startedLongAgo(forgotten);

    assertThat(endForgotten()).isEqualTo(1);

    assertThat(waiting(forgotten)).isEmpty();
    assertThat(terminal.payment(terminal.newest())).containsEntry("status", "canceled");
    String paid = takeOrder(cashier);
    start(paid, false);
    terminal.tap(reader, 0);
    startedLongAgo(paid);
    assertThat(endForgotten()).isEqualTo(1);
    assertThat(order(cashier, paid).get("payment").asString()).isEqualTo("PAID");
  }

  @Test
  void halfOnTheReader_halfInCash_andEachGuestTheirOwnDishes() {
    openDrawer(cashier, "50.00");
    String order = takeOrder(cashier);
    String line = order(cashier, order).get("lines").get(0).get("lineId").asString();

    Map<String, Object> own = new HashMap<>(ask(false));
    own.put("items", List.of(Map.of("lineId", line, "units", 1)));
    JsonNode part = json(startRaw(cashier, order, key(), own).expectStatus().isCreated());
    assertThat(part.get("amount").asString()).isEqualTo("3.20");
    terminal.tap(reader, 0);
    assertThat(look(order, part).get("due").asString()).isEqualTo("3.20");
    refused(startRaw(order, key(), false), 409, "ORDER_DUE_CHANGED");
    withKey(
            cashier,
            "/api/v1/orders/%s/till-payments".formatted(order),
            Map.of("way", "CASH", "due", "3.20"))
        .expectStatus()
        .isCreated();

    JsonNode paid = order(cashier, order);
    assertThat(paid.get("payment").asString()).isEqualTo("PAID");
    assertThat(paid.get("paymentMethod").asString()).isEqualTo("SPLIT");
  }

  @Test
  void refund_goesBackToTheCard_throughStripe() {
    openDrawer(cashier, "50.00");
    String order = paid();

    refused(refundCash(boss, order, "1.00"), 422, "REFUND_NOT_REFUNDABLE");
    Map<String, Object> ask = Map.of("kind", "AMOUNT", "amount", "2.00", "reason", "Cold food");
    refund(cashier, order, ask).expectStatus().isForbidden();
    JsonNode first = json(refund(boss, order, ask).expectStatus().isAccepted());
    assertThat(first.get("status").asString()).isEqualTo("PENDING");
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            assertThat(order(cashier, order).get("payment").asString())
                .isEqualTo("PARTIALLY_REFUNDED"));
    refund(boss, order, Map.of("kind", "FULL", "reason", "Cold food")).expectStatus().isAccepted();
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            assertThat(order(cashier, order).get("payment").asString()).isEqualTo("REFUNDED"));
    assertThat(terminal.calls()).filteredOn("POST /v1/refunds"::equals).hasSize(2);
    JsonNode tills = report().get("tillPayments");
    assertThat(tills.get(0).get("type").asString()).isEqualTo("CARD_READER");
    assertThat(tills.get(0).get("refunded").asString()).isEqualTo(TWO_COLAS);
  }

  @Test
  void dishTakenOffPaidOrder_sendsTheDifferenceToTheCard() {
    String order = paid();
    final String payment = order(cashier, order).get("tenders").get(0).get("id").asString();
    String cola = order(cashier, order).get("lines").get(0).get("lineId").asString();
    takeOneOff(order, cola);
    assertThat(order(cashier, order).get("balance").get("giveBack").asString()).isEqualTo("2.70");

    terminal.refunds("failed");
    giveBack(order, payment).expectStatus().isCreated();
    // The bank refused it, so the order still has it to give back.
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          assertThat(terminal.calls()).contains("POST /v1/refunds");
          assertThat(order(cashier, order).path("balance").path("giveBack").asString(""))
              .isEqualTo("2.70");
        });
    terminal.refunds("succeeded");
    JsonNode back = json(giveBack(order, payment).expectStatus().isCreated());

    assertThat(back.get("amount").asString()).isEqualTo("2.70");
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            assertThat(report().get("tillPayments").get(0).get("amount").asString())
                .isEqualTo("3.70"));
    JsonNode after = order(cashier, order);
    assertThat(after.has("balance")).isFalse();
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    // Stripe charged it, so staff can't say that their own machine did.
    refused(
        withKey(
            boss,
            "/api/v1/orders/%s/till-payments/%s/correction".formatted(order, payment),
            Map.of("way", "CARD")),
        422,
        "TILL_PAYMENT_NOT_CHANGEABLE");
  }

  @Test
  void orderCancelledWhileTheReaderAsks_takesNoCard_orSendsItBack() {
    String order = takeOrder(cashier);
    start(order, false);
    move(manager, order, Map.of("status", "CANCELLED")).expectStatus().isOk();
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            assertThat(terminal.payment(terminal.newest())).containsEntry("status", "canceled"));
    assertThat(waiting(order)).isEmpty();

    String late = takeOrder(cashier);
    start(late, false);
    terminal.tap(reader, 0);
    move(manager, late, Map.of("status", "CANCELLED")).expectStatus().isOk();

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(terminal.calls()).contains("POST /v1/refunds"));
    assertThat(order(cashier, late).get("payment").asString()).isNotEqualTo("PAID");
  }

  @Test
  void orderChangedWhileTheReaderAsks_hasTheRestToGiveBack() {
    String order = takeOrder(cashier);
    JsonNode started = start(order, false);
    takeOneOff(order, order(cashier, order).get("lines").get(0).get("lineId").asString());

    terminal.tap(reader, 0);

    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
    JsonNode after = order(cashier, order);
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("balance").get("giveBack").asString()).isEqualTo("2.70");
  }

  @Test
  void managersAddAndRemoveReaders_andStaffPickOne() {
    refused(
        manager.post(readersPath(), Map.of("code", "wrong-code-here", "label", "Bar")),
        422,
        "CARD_READER_CODE_REFUSED");
    cashier
        .post(readersPath(), Map.of("code", SimulatedTerminal.CODE, "label", "Bar"))
        .expectStatus()
        .isForbidden();
    final String bar = addReader("Bar");

    assertThat(readers().valueStream().map(row -> row.get("label").asString()))
        .containsExactly("Front counter", "Bar");
    remove(bar).expectStatus().isNoContent();
    assertThat(readers()).hasSize(1);
    refused(remove(bar), 404, "CARD_READER_NOT_FOUND");
    String order = takeOrder(cashier);
    Map<String, Object> gone = new HashMap<>(ask(false));
    gone.put("readerId", bar);
    refused(startRaw(cashier, order, key(), gone), 404, "CARD_READER_NOT_FOUND");
    // One place at Stripe, however many readers.
    assertThat(terminal.calls()).filteredOn("POST /v1/terminal/locations"::equals).hasSize(1);
  }

  private String paid() {
    String order = takeOrder(cashier);
    JsonNode started = start(order, false);
    terminal.tap(reader, 0);
    assertThat(look(order, started).get("state").asString()).isEqualTo("APPROVED");
    return order;
  }

  private String addReader(String label) {
    return json(manager
            .post(readersPath(), Map.of("code", SimulatedTerminal.CODE, "label", label))
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  private ResponseSpec remove(String readerId) {
    return manager.send(HttpMethod.DELETE, readersPath() + "/" + readerId, null, headers -> {});
  }

  private String readersPath() {
    return "/api/v1/locations/%s/card-readers".formatted(location);
  }

  private JsonNode readers() {
    return read(cashier, readersPath()).get("readers");
  }

  private Map<String, Object> ask(boolean tip) {
    return Map.of("readerId", reader, "due", TWO_COLAS, "askTip", tip);
  }

  private JsonNode start(String order, boolean tip) {
    return json(startRaw(order, key(), tip).expectStatus().isCreated());
  }

  private ResponseSpec startRaw(String order, String key, boolean tip) {
    return startRaw(cashier, order, key, ask(tip));
  }

  private static ResponseSpec startRaw(
      ApiSession by, String order, String key, Map<String, Object> ask) {
    return withKey(by, "/api/v1/orders/%s/reader-payments".formatted(order), key, ask);
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  private static String path(String order, JsonNode payment) {
    return "/api/v1/orders/%s/reader-payments/%s".formatted(order, payment.get("id").asString());
  }

  private JsonNode look(String order, JsonNode payment) {
    return read(cashier, path(order, payment));
  }

  private JsonNode waiting(String order) {
    return read(cashier, "/api/v1/orders/%s/reader-payments".formatted(order)).get("payments");
  }

  private JsonNode again(String order, JsonNode payment) {
    return json(
        cashier
            .post(path(order, payment) + "/again", Map.of("askTip", false))
            .expectStatus()
            .isOk());
  }

  private JsonNode cancel(String order, JsonNode payment) {
    return json(cashier.post(path(order, payment) + "/cancel", Map.of()).expectStatus().isOk());
  }

  private static ResponseSpec refund(ApiSession by, String order, Map<String, Object> body) {
    return withKey(by, "/api/v1/orders/%s/card-reader-refunds".formatted(order), body);
  }

  private ResponseSpec giveBack(String order, String payment) {
    return withKey(
        boss,
        "/api/v1/orders/%s/till-payments/%s/returns".formatted(order, payment),
        Map.of("reason", "One less"));
  }

  /** One cola less; the order is then whole again for somebody who settles the difference. */
  private void takeOneOff(String order, String cola) {
    takeOffWithoutManager();
    cashier
        .send(
            HttpMethod.PUT,
            "/api/v1/orders/%s/staff-order".formatted(order),
            Map.of(
                "fulfillment",
                "FOR_HERE",
                "lines",
                List.of(Map.of("lineId", cola, "quantity", 1)),
                "alsoPaid",
                true,
                "takeOffReason",
                "Guest changed their mind"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
  }

  private JsonNode report() {
    return read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);
  }

  private void event(String event) {
    StripeStub.deliverFrom(browser(tenant), location, event).expectStatus().isOk();
  }

  private int endForgotten() {
    return TwoTenants.as(tenant, readerPayments::endForgotten);
  }

  private void startedLongAgo(String order) {
    schemaOwner
        .jdbc()
        .sql("UPDATE payments SET created_at = created_at - interval '16 min' WHERE order_id = ?")
        .param(UUID.fromString(order))
        .update();
  }
}

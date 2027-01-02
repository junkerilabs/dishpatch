package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * Gift cards from the sale to the last cent (KAN-500): what a card does to the drawer, to orders,
 * to refunds and to the reports, and what happens when it is lost or used at two tills at once.
 */
class GiftCardE2eIT extends TillE2eTest {

  private static final String OWNER_PIN = "7306";

  private ApiSession boss;
  private String session;

  @BeforeEach
  void openTheDrawer_andSellCards() {
    personWithPin(Role.OWNER, OWNER_PIN);
    boss = onTill(till, OWNER_PIN);
    session = openDrawer(cashier, "100.00").get("id").asString();
    sellAtTills(true);
  }

  @Test
  void restaurantSellsNone_untilItsOwnerSwitchesItOn() {
    sellAtTills(false);

    refused(sell(cashier, Map.of("amount", "20.00", "way", "CASH")), 422, "GIFT_CARDS_NOT_SOLD");
    assertThat(read(cashier, "/api/v1/gift-cards/settings").get("soldAtTills").asBoolean())
        .isFalse();
    manager
        .send(
            HttpMethod.PUT,
            "/api/v1/gift-cards/settings",
            Map.of("soldAtTills", true),
            headers -> {})
        .expectStatus()
        .isForbidden();
  }

  @Test
  void cardsThatAreOut_payAfterSellingWasSwitchedOff() {
    final String code = card("10.00");
    sellAtTills(false);

    JsonNode settings = read(cashier, "/api/v1/gift-cards/settings");
    assertThat(settings.get("soldAtTills").asBoolean()).isFalse();
    assertThat(settings.get("takenAtTills").asBoolean()).isTrue();
    pay(cashier, takeOrder(cashier), code, TWO_COLAS).expectStatus().isCreated();
    String rest = takeOrder(cashier);
    pay(cashier, rest, code, TWO_COLAS).expectStatus().isCreated();
    assertThat(read(cashier, "/api/v1/gift-cards/settings").get("takenAtTills").asBoolean())
        .isFalse();
  }

  @Test
  void soldCard_isCashInTheDrawer_andNoFoodSale() {
    JsonNode sold =
        json(
            sell(cashier, Map.of("amount", "50.00", "way", "CASH", "recipient", "Mom"))
                .expectStatus()
                .isCreated());

    String code = sold.get("code").asString();
    assertThat(code).matches("([2-9A-HJ-NP-Z]{4}-){3}[2-9A-HJ-NP-Z]{4}");
    assertThat(sold.get("balance").asString()).isEqualTo("50.00");
    JsonNode found = find(code.toLowerCase(Locale.ROOT).replace("-", " "));
    assertThat(found.get("id").asString()).isEqualTo(sold.get("giftCardId").asString());
    assertThat(found.get("balance").asString()).isEqualTo("50.00");
    assertThat(found.get("recipient").asString()).isEqualTo("Mom");
    assertThat(found.toString()).doesNotContain(code, code.replace("-", ""));
    refused(look("2222-2222-2222-2222"), 404, "GIFT_CARD_NOT_FOUND");

    JsonNode drawer = read(manager, drawers() + "/" + session);
    assertThat(drawer.get("expected").asString()).isEqualTo("150.00");
    assertThat(drawer.get("giftCards").get(0).get("type").asString()).isEqualTo("CASH");
    assertThat(drawer.get("giftCards").get(0).get("sold").asString()).isEqualTo("50.00");
    assertThat(drawer.get("tenders").get(0).get("sales").asString()).isEqualTo("0.00");
    assertThat(read(owner, "/api/v1/orders/analytics/summary").get("currencies").isEmpty())
        .isTrue();
    assertThat(sum("sold")).isEqualTo("50.00");
    assertThat(sum("open")).isEqualTo("50.00");
  }

  @Test
  void retriedSale_getsTheSameCard() {
    Map<String, Object> body = Map.of("amount", "20.00", "way", "CASH");
    JsonNode first = json(withKey(cashier, cards(), "sale-1", body).expectStatus().isCreated());
    JsonNode again = json(withKey(cashier, cards(), "sale-1", body).expectStatus().isCreated());

    assertThat(again).isEqualTo(first);
    assertThat(expected()).isEqualTo("120.00");
  }

  @Test
  void cardPaysOverSeveralVisits_andTheLastOneTakesWhatIsLeft() {
    String code = card("10.00");
    String first = takeOrder(cashier);

    JsonNode paid = json(pay(cashier, first, code, TWO_COLAS).expectStatus().isCreated());

    assertThat(paid.get("type").asString()).isEqualTo("GIFT_CARD");
    assertThat(paid.get("amount").asString()).isEqualTo(TWO_COLAS);
    assertThat(paid.get("giftCardLeft").asString()).isEqualTo("3.60");
    JsonNode order = order(cashier, first);
    assertThat(order.get("payment").asString()).isEqualTo("PAID");
    assertThat(order.get("paymentMethod").asString()).isEqualTo("GIFT_CARD");
    assertThat(order.get("tenders").get(0).get("reference").asString())
        .isEqualTo(code.substring(15));
    assertThat(order.get("tenders").get(0).get("giftCardLeft").asString()).isEqualTo("3.60");

    String second = takeOrder(cashier);
    JsonNode part = json(pay(cashier, second, code, TWO_COLAS).expectStatus().isCreated());

    assertThat(part.get("amount").asString()).isEqualTo("3.60");
    assertThat(part.get("giftCardLeft").asString()).isEqualTo("0.00");
    assertThat(part.get("due").asString()).isEqualTo("2.80");
    refused(pay(cashier, second, code, "2.80"), 422, "GIFT_CARD_EMPTY");
    withKey(cashier, path(second), Map.of("way", "CASH", "due", "2.80")).expectStatus().isCreated();
    assertThat(order(cashier, second).get("paymentMethod").asString()).isEqualTo("SPLIT");

    JsonNode report = read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);
    assertThat(report.get("totals").get("sales").asString()).isEqualTo("12.80");
    assertThat(report.get("tillPayments").valueStream())
        .filteredOn(row -> row.get("type").asString().equals("GIFT_CARD"))
        .extracting(row -> row.get("amount").asString())
        .containsExactly("10.00");
    assertThat(sum("spent")).isEqualTo("10.00");
    assertThat(sum("open")).isEqualTo("0.00");
    // 100.00, the card's 10.00 and the last 2.80.
    assertThat(expected()).isEqualTo("112.80");
  }

  @Test
  void refundAndGivingBack_putMoneyOnTheCardAgain() {
    String code = card("20.00");
    String order = takeOrder(cashier);
    final String payment =
        json(pay(cashier, order, code, TWO_COLAS).expectStatus().isCreated()).get("id").asString();

    refused(
        withKey(
            boss,
            "/api/v1/orders/%s/cash-refunds".formatted(order),
            Map.of("kind", "FULL", "reason", "Cold food")),
        422,
        "REFUND_NOT_REFUNDABLE");
    refused(
        withKey(boss, "%s/%s/correction".formatted(path(order), payment), Map.of("way", "CASH")),
        422,
        "TILL_PAYMENT_NOT_CHANGEABLE");
    withKey(
            manager,
            "/api/v1/orders/%s/gift-card-refunds".formatted(order),
            Map.of("kind", "AMOUNT", "amount", "2.00", "reason", "Cold food"))
        .expectStatus()
        .isCreated();

    assertThat(find(code).get("balance").asString()).isEqualTo("15.60");
    assertThat(order(cashier, order).get("payment").asString()).isEqualTo("PARTIALLY_REFUNDED");
    assertThat(sum("putBack")).isEqualTo("2.00");

    String held = takeOrder(cashier);
    String part =
        json(withKey(
                    cashier,
                    path(held),
                    Map.of(
                        "way",
                        "GIFT_CARD",
                        "giftCardCode",
                        code,
                        "amount",
                        "3.00",
                        "due",
                        TWO_COLAS))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    withKey(
            boss,
            "%s/%s/returns".formatted(path(held), part),
            Map.of("reason", "Pays cash after all"))
        .expectStatus()
        .isCreated();

    assertThat(find(code).get("balance").asString()).isEqualTo("15.60");
    assertThat(expected()).isEqualTo("120.00");
  }

  @Test
  void addingAndPayingOut_moveTheCashInTheDrawer() {
    String code = card("5.00");
    String id = find(code).get("id").asString();

    JsonNode more =
        json(
            withKey(cashier, cards() + "/" + id + "/additions", money("7.50", "CASH"))
                .expectStatus()
                .isCreated());
    assertThat(more.get("balance").asString()).isEqualTo("12.50");
    withKey(
            cashier,
            cards() + "/" + id + "/additions",
            Map.of("amount", "10.00", "way", "CARD", "reference", "4242"))
        .expectStatus()
        .isCreated();
    refused(
        withKey(cashier, cards() + "/" + id + "/additions", money("1978.00", "CASH")),
        422,
        "GIFT_CARD_AMOUNT_INVALID");
    assertThat(expected()).isEqualTo("112.50");

    withKey(cashier, cards() + "/" + id + "/payouts", money("1.00", "CASH"))
        .expectStatus()
        .isForbidden();
    refused(
        withKey(boss, cards() + "/" + id + "/payouts", money("22.51", "CASH")),
        422,
        "GIFT_CARD_AMOUNT_INVALID");
    JsonNode rest =
        json(
            withKey(boss, cards() + "/" + id + "/payouts", Map.of("way", "CASH"))
                .expectStatus()
                .isCreated());

    assertThat(rest.get("amount").asString()).isEqualTo("22.50");
    assertThat(rest.get("balance").asString()).isEqualTo("0.00");
    assertThat(expected()).isEqualTo("90.00");
    refused(
        withKey(boss, cards() + "/" + id + "/payouts", Map.of("way", "CASH")),
        422,
        "GIFT_CARD_EMPTY");
    JsonNode closed =
        json(
            manager
                .post(drawers() + "/" + session + "/close", Map.of("counted", "90.00"))
                .expectStatus()
                .isOk());
    assertThat(closed.get("expected").asString()).isEqualTo("90.00");
    assertThat(closed.get("difference").asString()).isEqualTo("0.00");
    assertThat(closed.get("giftCards").valueStream())
        .extracting(row -> row.get("sold").asString() + " " + row.get("paidOut").asString())
        .containsExactly("12.50 22.50", "10.00 0.00");
  }

  @Test
  void managersLimit_coversPayoutsAndRefundsOfOneDayTogether() {
    final String order = takeOrder(cashier);
    final String first = find(card("40.00")).get("id").asString();
    final String second = find(card("40.00")).get("id").asString();
    withKey(cashier, path(order), Map.of("way", "CASH", "due", TWO_COLAS))
        .expectStatus()
        .isCreated();

    // Managers give back 2.00 here.
    payOut(manager, first, "1.00").expectStatus().isCreated();
    refused(payOut(manager, second, "1.01"), 403, "REFUND_NEEDS_OWNER");
    payOut(manager, second, "0.50").expectStatus().isCreated();
    String cash = "/api/v1/orders/%s/cash-refunds".formatted(order);
    refused(
        withKey(manager, cash, Map.of("kind", "AMOUNT", "amount", "0.51", "reason", "Cold")),
        403,
        "REFUND_NEEDS_OWNER");
    withKey(manager, cash, Map.of("kind", "AMOUNT", "amount", "0.50", "reason", "Cold"))
        .expectStatus()
        .isCreated();
    refused(payOut(manager, second, "0.01"), 403, "REFUND_NEEDS_OWNER");

    payOut(boss, second, "20.00").expectStatus().isCreated();
  }

  @Test
  void lostCard_isBlocked_andAnotherTakesItsPlace() {
    String code = card("30.00");
    String id = find(code).get("id").asString();
    String order = takeOrder(cashier);
    pay(cashier, order, code, TWO_COLAS).expectStatus().isCreated();

    block(id, true);
    String next = takeOrder(cashier);
    refused(pay(cashier, next, code, TWO_COLAS), 422, "GIFT_CARD_BLOCKED");
    block(id, false);
    JsonNode replaced =
        json(
            owner
                .post("/api/v1/gift-cards/" + id + "/replacement", Map.of())
                .expectStatus()
                .isCreated());

    String fresh = replaced.get("code").asString();
    assertThat(find(fresh).get("balance").asString()).isEqualTo("23.60");
    assertThat(find(code).get("balance").asString()).isEqualTo("0.00");
    refused(pay(cashier, next, code, TWO_COLAS), 422, "GIFT_CARD_BLOCKED");
    refused(
        owner.post("/api/v1/gift-cards/" + id + "/replacement", Map.of()),
        422,
        "GIFT_CARD_BLOCKED");
    // A refund of what the lost card paid goes to the new one.
    withKey(
            boss,
            "/api/v1/orders/%s/gift-card-refunds".formatted(order),
            Map.of("kind", "FULL", "reason", "Cold food"))
        .expectStatus()
        .isCreated();
    assertThat(find(fresh).get("balance").asString()).isEqualTo("30.00");
    assertThat(sum("open")).isEqualTo("30.00");

    JsonNode lost = read(owner, "/api/v1/gift-cards/" + id);
    assertThat(lost.get("card").get("blocked").asBoolean()).isTrue();
    assertThat(kinds(lost)).containsExactly("MOVED_OUT", "SPENT", "SOLD");
    String freshId = replaced.get("card").get("id").asString();
    JsonNode other = read(owner, "/api/v1/gift-cards/" + freshId);
    assertThat(kinds(other)).containsExactly("PUT_BACK", "MOVED_IN");
    assertThat(other.get("entries").get(0).get("orderId").asString()).isEqualTo(order);
  }

  @Test
  void admin_findsCardsByTheEndOfTheCodeAndByName() {
    String mom =
        json(sell(cashier, Map.of("amount", "5.00", "way", "CASH", "recipient", "Mom 100%"))
                .expectStatus()
                .isCreated())
            .get("lastFour")
            .asString();
    card("6.00");

    assertThat(balances("")).containsExactly("6.00", "5.00");
    assertThat(balances("?search=" + mom.toLowerCase(Locale.ROOT))).contains("5.00");
    assertThat(balances("?search=mom")).containsExactly("5.00");
    assertThat(balances("?search=nobody")).isEmpty();
    assertThat(balances("?blocked=true")).isEmpty();
    cashier
        .send(HttpMethod.GET, "/api/v1/gift-cards", null, headers -> {})
        .expectStatus()
        .isForbidden();
  }

  @RepeatedTest(3)
  void twoTillsAtOnce_neverSpendMoreThanIsOnTheCard() {
    String code = card("8.00");
    ApiSession second = onTill(pairTill("Bar"), STAFF_PIN);
    final String one = takeOrder(cashier);
    final String two = takeOrder(second);

    List<JsonNode> answers =
        Stream.of(
                CompletableFuture.supplyAsync(() -> json(pay(cashier, one, code, TWO_COLAS))),
                CompletableFuture.supplyAsync(() -> json(pay(second, two, code, TWO_COLAS))))
            .toList()
            .stream()
            .map(CompletableFuture::join)
            .toList();

    assertThat(answers)
        .extracting(answer -> answer.get("amount").asString())
        .containsExactlyInAnyOrder("6.40", "1.60");
    assertThat(find(code).get("balance").asString()).isEqualTo("0.00");
    assertThat(sum("spent")).isEqualTo("8.00");
  }

  @Test
  void cardOfAnotherRestaurant_paysNothingHere() {
    String code = card("8.00");
    openRestaurant();
    openDrawer(cashier, "0.00");

    refused(look(code), 404, "GIFT_CARD_NOT_FOUND");
    refused(pay(cashier, takeOrder(cashier), code, TWO_COLAS), 404, "GIFT_CARD_NOT_FOUND");
  }

  private void sellAtTills(boolean sold) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/gift-cards/settings",
            Map.of("soldAtTills", sold),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private String cards() {
    return "/api/v1/locations/%s/gift-cards".formatted(location);
  }

  private ResponseSpec sell(ApiSession by, Map<String, Object> body) {
    return withKey(by, cards(), body);
  }

  /** A card sold for cash; its code. */
  private String card(String amount) {
    return json(sell(cashier, money(amount, "CASH")).expectStatus().isCreated())
        .get("code")
        .asString();
  }

  private ResponseSpec payOut(ApiSession by, String card, String amount) {
    return withKey(by, cards() + "/" + card + "/payouts", money(amount, "CASH"));
  }

  private static Map<String, Object> money(String amount, String way) {
    return new HashMap<>(Map.of("amount", amount, "way", way));
  }

  private ResponseSpec look(String code) {
    return cashier.post(cards() + "/lookup", Map.of("code", code));
  }

  private JsonNode find(String code) {
    return json(look(code).expectStatus().isOk());
  }

  private static String path(String order) {
    return "/api/v1/orders/%s/till-payments".formatted(order);
  }

  private static ResponseSpec pay(ApiSession by, String order, String code, String due) {
    return withKey(by, path(order), Map.of("way", "GIFT_CARD", "giftCardCode", code, "due", due));
  }

  private void block(String id, boolean blocked) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/gift-cards/%s/blocked".formatted(id),
            Map.of("blocked", blocked),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private String expected() {
    return read(manager, drawers() + "/" + session).get("expected").asString();
  }

  private String sum(String of) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    return read(
            owner,
            "%s/report?from=%s&to=%s".formatted(cards(), today.minusDays(1), today.plusDays(1)))
        .get(of)
        .get("amount")
        .asString();
  }

  private List<String> balances(String query) {
    return read(owner, "/api/v1/gift-cards" + query)
        .get("content")
        .valueStream()
        .map(card -> card.get("balance").asString())
        .toList();
  }

  private static List<String> kinds(JsonNode detail) {
    return detail.get("entries").valueStream().map(entry -> entry.get("kind").asString()).toList();
  }
}

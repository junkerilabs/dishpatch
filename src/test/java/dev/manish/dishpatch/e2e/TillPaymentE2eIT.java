package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * An order paid in several ways at a till, changed after it was paid, with a tip on the card, and
 * with a payment that was recorded wrong: what each does to the order, the drawer, the refunds and
 * the reports.
 */
class TillPaymentE2eIT extends TillE2eTest {

  private static final String OWNER_PIN = "7306";
  private static final Map<String, Object> PLATTER =
      Map.of("customItem", Map.of("name", "Party platter", "price", "10.00"), "quantity", 1);

  private ApiSession boss;
  private String session;

  @BeforeEach
  void openTheDrawer() {
    personWithPin(Role.OWNER, OWNER_PIN);
    boss = onTill(till, OWNER_PIN);
    session = openDrawer(cashier, "100.00").get("id").asString();
    takeOffWithoutManager();
  }

  @Test
  void halfCashHalfCard_paysOneOrder_andCountsInTheDrawerAndTheReport() {
    String order = takeOrder(cashier);

    JsonNode half =
        json(
            pay(order, Map.of("way", "CASH", "amount", "3.20", "due", TWO_COLAS, "given", "5"))
                .expectStatus()
                .isCreated());

    assertThat(half.get("change").asString()).isEqualTo("1.80");
    assertThat(half.get("due").asString()).isEqualTo("3.20");
    JsonNode between = order(cashier, order);
    assertThat(between.get("payment").asString()).isEqualTo("CASH_DUE");
    assertThat(between.get("balance").get("paid").asString()).isEqualTo("3.20");
    assertThat(between.get("balance").get("due").asString()).isEqualTo("3.20");
    assertThat(read(cashier, "/api/v1/orders?unpaid=true").toString()).contains("\"balance\"");
    // A till from before this would take the whole total again.
    refused(payCash(cashier, order, "10"), 409, "ORDER_PART_PAID");
    refused(
        withKey(cashier, "/api/v1/orders/%s/card-machine-payments".formatted(order), Map.of()),
        409,
        "ORDER_PART_PAID");
    refused(move(cashier, order, Map.of("status", "SERVED")), 422, "ORDER_NOT_PAID");
    refused(move(manager, order, Map.of("status", "CANCELLED")), 422, "ORDER_CASH_NOT_RETURNED");
    refused(
        pay(order, Map.of("way", "CARD", "amount", "3.21", "due", "3.20")),
        422,
        "PART_PAYMENT_INVALID");

    JsonNode rest =
        json(
            pay(order, Map.of("way", "CARD", "due", "3.20", "reference", "4242"))
                .expectStatus()
                .isCreated());

    assertThat(rest.get("amount").asString()).isEqualTo("3.20");
    assertThat(rest.get("due").asString()).isEqualTo("0.00");
    JsonNode paid = order(cashier, order);
    assertThat(paid.get("payment").asString()).isEqualTo("PAID");
    assertThat(paid.get("paymentMethod").asString()).isEqualTo("SPLIT");
    assertThat(paid.has("balance")).isFalse();
    assertThat(texts(paid.get("tenders"), "type")).containsExactly("CASH", "CARD");
    assertThat(texts(paid.get("tenders"), "left")).containsExactly("3.20", "3.20");
    refused(pay(order, Map.of("way", "CASH", "due", "1")), 409, "ORDER_ALREADY_PAID");
    assertThat(expected()).isEqualTo("103.20");

    JsonNode report = report();
    assertThat(report.get("totals").get("sales").asString()).isEqualTo(TWO_COLAS);
    assertThat(report.get("byPaymentMethod").valueStream())
        .filteredOn(row -> row.get("orders").asInt() > 0)
        .extracting(row -> row.get("paymentMethod").asString())
        .containsExactly("SPLIT");
    assertThat(texts(report.get("tillPayments"), "amount")).containsExactly("3.20", "3.20");
  }

  /** What tills took stays taken, so staff who handed the wrong order over take that back. */
  @Test
  void splitOrderHandedOverByMistake_goesOneStepBack_andStaysPaid() {
    String order = takeOrder(cashier);
    pay(order, Map.of("way", "CASH", "amount", "3.20", "due", TWO_COLAS))
        .expectStatus()
        .isCreated();
    pay(order, Map.of("way", "CARD", "due", "3.20")).expectStatus().isCreated();
    move(cashier, order, Map.of("status", "READY")).expectStatus().isOk();
    move(cashier, order, Map.of("status", "SERVED")).expectStatus().isOk();

    JsonNode back =
        json(
            cashier
                .send(
                    HttpMethod.POST,
                    "/api/v1/orders/%s/status/undo".formatted(order),
                    null,
                    headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
                .expectStatus()
                .isOk());

    assertThat(back.get("status").asString()).isEqualTo("READY");
    assertThat(back.get("payment").asString()).isEqualTo("PAID");
    assertThat(back.get("paymentMethod").asString()).isEqualTo("SPLIT");
    assertThat(expected()).isEqualTo("103.20");
    move(cashier, order, Map.of("status", "SERVED")).expectStatus().isOk();
  }

  @Test
  void eachGuestPaysTheirOwnDishes_andTheLastPaysTheRest() {
    String order = takeBig();
    JsonNode lines = order(cashier, order).get("lines");
    String cola = lines.get(0).get("lineId").asString();
    final String platter = lines.get(1).get("lineId").asString();
    final List<Map<String, Object>> oneCola = List.of(Map.of("lineId", cola, "units", 1));

    JsonNode quote =
        json(cashier.post(path(order) + "/quote", Map.of("items", oneCola)).expectStatus().isOk());

    // 17.20 for 15.00 of dishes: each dollar of them carries 1.1466.
    assertThat(quote.get("amount").asString()).isEqualTo("2.87");
    assertThat(quote.get("due").asString()).isEqualTo("17.20");
    JsonNode first =
        json(
            pay(order, Map.of("way", "CASH", "items", oneCola, "due", "17.20"))
                .expectStatus()
                .isCreated());
    assertThat(first.get("amount").asString()).isEqualTo("2.87");
    JsonNode tender = order(cashier, order).get("tenders").get(0);
    assertThat(tender.get("items").get(0).get("lineId").asString()).isEqualTo(cola);
    assertThat(tender.get("items").get(0).get("units").asInt()).isEqualTo(1);
    refused(
        pay(
            order,
            Map.of(
                "way",
                "CARD",
                "items",
                List.of(Map.of("lineId", cola, "units", 2)),
                "due",
                "14.33")),
        422,
        "PART_PAYMENT_INVALID");

    JsonNode last =
        json(
            pay(
                    order,
                    Map.of(
                        "way",
                        "CARD",
                        "items",
                        List.of(
                            Map.of("lineId", cola, "units", 1),
                            Map.of("lineId", platter, "units", 1)),
                        "due",
                        "14.33",
                        "tip",
                        "2.00"))
                .expectStatus()
                .isCreated());

    assertThat(last.get("amount").asString()).isEqualTo("16.33");
    assertThat(last.get("due").asString()).isEqualTo("0.00");
    JsonNode paid = order(cashier, order);
    assertThat(paid.get("payment").asString()).isEqualTo("PAID");
    assertThat(paid.get("totals").get("tip").asString()).isEqualTo("2.00");
    assertThat(paid.get("totals").get("total").asString()).isEqualTo("19.20");
  }

  @Test
  void refund_ofSplitOrder_goesBackOnEachPayment() {
    String order = takeOrder(cashier);
    final String cash = id(pay(order, Map.of("way", "CASH", "amount", "4.40", "due", TWO_COLAS)));
    final String card = id(pay(order, Map.of("way", "CARD", "due", "2.00")));

    // Everything in cash is more than came in that way.
    refused(refund(boss, order, "cash", Map.of("kind", "FULL")), 422, "REFUND_EXCEEDS_REMAINING");
    refused(
        refund(boss, order, "cash", Map.of("kind", "FULL", "paymentId", card)),
        422,
        "REFUND_NOT_REFUNDABLE");
    // A till from before this names no payment; the cash one has enough left.
    refund(manager, order, "cash", Map.of("kind", "AMOUNT", "amount", "1.40"))
        .expectStatus()
        .isCreated();
    JsonNode quote =
        json(
            boss.post(
                    "/api/v1/orders/%s/refunds/quote".formatted(order),
                    Map.of("kind", "FULL", "paymentId", cash))
                .expectStatus()
                .isOk());
    assertThat(quote.get("amount").asString()).isEqualTo("3.00");
    JsonNode restOfCash =
        json(
            refund(boss, order, "cash", Map.of("kind", "FULL", "paymentId", cash))
                .expectStatus()
                .isCreated());
    assertThat(restOfCash.get("amount").asString()).isEqualTo("3.00");
    assertThat(restOfCash.get("paidBackInFull").asBoolean()).isFalse();
    refused(
        refund(boss, order, "cash", Map.of("kind", "AMOUNT", "amount", "0.10")),
        422,
        "REFUND_NOT_REFUNDABLE");
    assertThat(order(cashier, order).get("payment").asString()).isEqualTo("PARTIALLY_REFUNDED");
    JsonNode last =
        json(
            refund(boss, order, "card-machine", Map.of("kind", "FULL", "paymentId", card))
                .expectStatus()
                .isCreated());

    assertThat(last.get("amount").asString()).isEqualTo("2.00");
    assertThat(last.get("paidBackInFull").asBoolean()).isTrue();
    JsonNode after = order(cashier, order);
    assertThat(after.get("payment").asString()).isEqualTo("REFUNDED");
    assertThat(after.get("totals").get("refunded").asString()).isEqualTo(TWO_COLAS);
    assertThat(expected()).isEqualTo("100.00");
    JsonNode report = report();
    assertThat(texts(report.get("tillPayments"), "refunded"))
        .containsExactlyInAnyOrder("4.40", "2.00");
    move(boss, order, Map.of("status", "CANCELLED")).expectStatus().isOk();
  }

  @Test
  void dishTakenOffPaidOrder_givesTheDifferenceBack() {
    String order = takeBig();
    final String payment =
        json(payCash(cashier, order, "20").expectStatus().isCreated()).get("id").asString();
    String cola = line(order, 0);
    // Without saying that it settles the difference, as a till from before this.
    refused(change(order, false, cola, 2), 422, "ORDER_NOT_CHANGEABLE");

    JsonNode less = json(change(order, true, cola, 2).expectStatus().isOk());

    assertThat(less.get("totals").get("total").asString()).isEqualTo(TWO_COLAS);
    assertThat(less.get("payment").asString()).isEqualTo("PAID");
    assertThat(less.get("balance").get("giveBack").asString()).isEqualTo("10.80");
    refused(move(cashier, order, Map.of("status", "SERVED")), 422, "ORDER_NOT_PAID");
    refused(refundCash(boss, order, "1.00"), 422, "REFUND_NOT_REFUNDABLE");
    giveBack(cashier, order, payment, Map.of()).expectStatus().isForbidden();
    refused(giveBack(manager, order, payment, Map.of()), 403, "REFUND_NEEDS_OWNER");
    refused(giveBack(boss, order, payment, Map.of("amount", "10.81")), 422, "TILL_RETURN_TOO_MUCH");
    giveBack(boss, order, payment, Map.of("amount", "0.80")).expectStatus().isCreated();
    JsonNode back = json(giveBack(boss, order, payment, Map.of()).expectStatus().isCreated());

    assertThat(back.get("amount").asString()).isEqualTo("10.00");
    assertThat(back.get("kind").asString()).isEqualTo("DIFFERENCE");
    JsonNode after = order(cashier, order);
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.has("balance")).isFalse();
    assertThat(after.get("totals").get("refunded").asString()).isEqualTo("0.00");
    assertThat(after.get("tenders").get(1).get("difference").asBoolean()).isTrue();
    assertThat(after.get("tenders").get(0).get("left").asString()).isEqualTo(TWO_COLAS);
    refused(giveBack(boss, order, payment, Map.of()), 422, "TILL_RETURN_TOO_MUCH");
    assertThat(expected()).isEqualTo("106.40");
    JsonNode report = report();
    assertThat(report.get("totals").get("sales").asString()).isEqualTo(TWO_COLAS);
    assertThat(report.get("totals").get("refunded").asString()).isEqualTo("0.00");
    assertThat(texts(report.get("tillPayments"), "amount")).containsExactly(TWO_COLAS);
    // And what is left can still be refunded, no more.
    refund(boss, order, "cash", Map.of("kind", "FULL")).expectStatus().isCreated();
    assertThat(order(cashier, order).get("payment").asString()).isEqualTo("REFUNDED");
    assertThat(expected()).isEqualTo("100.00");
    refused(change(order, true, cola, 1), 422, "ORDER_NOT_CHANGEABLE");
  }

  @Test
  void dishAddedToPaidOrder_leavesTheRestToPay() {
    String order = takeOrder(cashier);
    withKey(cashier, "/api/v1/orders/%s/card-machine-payments".formatted(order), Map.of())
        .expectStatus()
        .isCreated();
    String cola = line(order, 0);

    JsonNode more = json(change(order, true, cola, 4).expectStatus().isOk());

    assertThat(more.get("totals").get("total").asString()).isEqualTo("11.80");
    assertThat(more.get("payment").asString()).isEqualTo("CASH_DUE");
    assertThat(more.get("balance").get("paid").asString()).isEqualTo(TWO_COLAS);
    assertThat(more.get("balance").get("due").asString()).isEqualTo("5.40");
    assertThat(read(cashier, "/api/v1/orders?unpaid=true").toString()).contains(order);
    pay(order, Map.of("way", "CARD", "due", "5.40")).expectStatus().isCreated();

    JsonNode after = order(cashier, order);
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    // Twice by card is still by card.
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CARD_AT_TILL");
    assertThat(after.get("tenders")).hasSize(2);
    // The same total again, after another change, asks for nothing.
    json(change(order, true, cola, 4).expectStatus().isOk());
    assertThat(order(cashier, order).has("balance")).isFalse();
  }

  @Test
  void partPaid_goesBackWithItsTip_whenTheGuestPaysAnotherWay() {
    String order = takeOrder(cashier);
    String card =
        id(pay(order, Map.of("way", "CARD", "amount", "3.00", "due", TWO_COLAS, "tip", "1.00")));
    assertThat(order(cashier, order).get("totals").get("total").asString()).isEqualTo("7.40");
    assertThat(order(cashier, order).get("balance").get("due").asString()).isEqualTo("3.40");
    refused(giveBack(boss, order, card, Map.of("amount", "3.00")), 422, "TILL_RETURN_TOO_MUCH");

    JsonNode back = json(giveBack(boss, order, card, Map.of()).expectStatus().isCreated());

    assertThat(back.get("amount").asString()).isEqualTo("4.00");
    JsonNode unpaid = order(cashier, order);
    assertThat(unpaid.get("totals").get("total").asString()).isEqualTo(TWO_COLAS);
    assertThat(unpaid.get("totals").get("tip").asString()).isEqualTo("0.00");
    assertThat(unpaid.get("payment").asString()).isEqualTo("CASH_DUE");
    assertThat(unpaid.has("balance")).isFalse();
    assertThat(unpaid.get("tenders")).hasSize(2);
    refused(giveBack(boss, order, card, Map.of()), 422, "TILL_PAYMENT_NOT_CHANGEABLE");
    // Nothing is held any more, so a till from before this takes it whole.
    payCash(cashier, order, "10").expectStatus().isCreated();
    assertThat(order(cashier, order).get("paymentMethod").asString()).isEqualTo("CASH_AT_TILL");
    assertThat(expected()).isEqualTo("106.40");
  }

  @Test
  void tip_isRecordedAfterTheCard_andGoesBackWithTheWholeRefund() {
    String order = takeOrder(cashier);
    final String card =
        json(withKey(cashier, "/api/v1/orders/%s/card-machine-payments".formatted(order), Map.of())
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();

    JsonNode tipped = json(tip(order, card, "1.50").expectStatus().isOk());

    assertThat(tipped.get("amount").asString()).isEqualTo("7.90");
    assertThat(tipped.get("total").asString()).isEqualTo("7.90");
    tip(order, card, "1.00").expectStatus().isOk();
    JsonNode after = order(cashier, order);
    assertThat(after.get("totals").get("tip").asString()).isEqualTo("1.00");
    assertThat(after.get("totals").get("total").asString()).isEqualTo("7.40");
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("tenders").get(0).get("tip").asString()).isEqualTo("1.00");
    JsonNode report = report();
    assertThat(report.get("totals").get("tips").asString()).isEqualTo("1.00");
    assertThat(report.get("totals").get("foodSales").asString()).isEqualTo("5.00");
    assertThat(report.get("tillPayments").get(0).get("tips").asString()).isEqualTo("1.00");

    JsonNode refund =
        json(
            refund(boss, order, "card-machine", Map.of("kind", "FULL")).expectStatus().isCreated());
    assertThat(refund.get("amount").asString()).isEqualTo("7.40");
    refused(tip(order, card, "2.00"), 422, "TILL_PAYMENT_NOT_CHANGEABLE");

    String cash = takeOrder(cashier);
    String paid =
        json(payCash(cashier, cash, "10").expectStatus().isCreated()).get("id").asString();
    refused(tip(cash, paid, "1.00"), 422, "TILL_PAYMENT_NOT_CHANGEABLE");
  }

  @Test
  void cashRecordedAsCard_isPutRight_inTheDrawerItWentInto() {
    String order = takeOrder(cashier);
    final String wrong =
        json(withKey(cashier, "/api/v1/orders/%s/card-machine-payments".formatted(order), Map.of())
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    tip(order, wrong, "1.00").expectStatus().isOk();
    assertThat(expected()).isEqualTo("100.00");
    correct(cashier, order, wrong, Map.of("way", "CASH")).expectStatus().isForbidden();
    refused(
        correct(manager, order, wrong, Map.of("way", "CARD")), 422, "TILL_PAYMENT_NOT_CHANGEABLE");

    // From another till, whose own drawer is closed.
    ApiSession bar = onTill(pairTill("Bar"), MANAGER_PIN);
    JsonNode right =
        json(correct(bar, order, wrong, Map.of("way", "CASH")).expectStatus().isCreated());

    assertThat(right.get("type").asString()).isEqualTo("CASH");
    assertThat(right.get("amount").asString()).isEqualTo(TWO_COLAS);
    assertThat(right.get("drawerSessionId").asString()).isEqualTo(session);
    JsonNode after = order(cashier, order);
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CASH_AT_TILL");
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("totals").get("total").asString()).isEqualTo(TWO_COLAS);
    assertThat(after.get("tenders")).hasSize(1);
    assertThat(after.get("tenders").get(0).get("correctedFrom").asString()).isEqualTo("CARD");
    assertThat(after.get("tenders").get(0).get("staffId").asString()).isEqualTo(staffId.toString());
    assertThat(expected()).isEqualTo("106.40");
    refused(
        correct(manager, order, wrong, Map.of("way", "CASH")), 422, "TILL_PAYMENT_NOT_CHANGEABLE");

    // And back: the drawer no longer expects it.
    final String cash = right.get("id").asString();
    correct(manager, order, cash, Map.of("way", "GRUBHUB", "reference", "#8F3A-21C7"))
        .expectStatus()
        .isCreated();
    assertThat(order(cashier, order).get("paymentMethod").asString()).isEqualTo("GRUBHUB");
    assertThat(expected()).isEqualTo("100.00");
    assertThat(texts(report().get("tillPayments"), "type")).containsExactly("GRUBHUB");
  }

  @Test
  void correction_afterTheDrawerWasCounted_keepsItsCount() {
    String order = takeOrder(cashier);
    final String wrong =
        json(withKey(cashier, "/api/v1/orders/%s/card-machine-payments".formatted(order), Map.of())
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    manager
        .post(drawers() + "/%s/close".formatted(session), Map.of("counted", "106.40"))
        .expectStatus()
        .isOk();

    correct(manager, order, wrong, Map.of("way", "CASH")).expectStatus().isCreated();

    JsonNode counted = read(manager, drawers() + "/" + session);
    assertThat(counted.get("expected").asString()).isEqualTo("100.00");
    assertThat(order(cashier, order).get("paymentMethod").asString()).isEqualTo("CASH_AT_TILL");
    // The next drawer never had it.
    session = openDrawer(cashier, "50.00").get("id").asString();
    assertThat(expected()).isEqualTo("50.00");
  }

  @Test
  void partOfSplit_isPutRight_andServiceTakesNoPart() {
    String order = takeOrder(cashier);
    final String first = id(pay(order, Map.of("way", "CASH", "amount", "3.00", "due", TWO_COLAS)));
    refused(
        correct(manager, order, first, Map.of("way", "DOORDASH")),
        422,
        "TILL_PAYMENT_NOT_CHANGEABLE");
    pay(order, Map.of("way", "CARD", "due", "3.40")).expectStatus().isCreated();

    correct(manager, order, first, Map.of("way", "CARD", "reference", "77"))
        .expectStatus()
        .isCreated();

    JsonNode after = order(cashier, order);
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CARD_AT_TILL");
    assertThat(texts(after.get("tenders"), "type")).containsExactly("CARD", "CARD");
    assertThat(expected()).isEqualTo("100.00");
  }

  @Test
  void drawerReport_listsWhatItsTillTookByCard_withTheTips() {
    String first = takeOrder(cashier);
    pay(first, Map.of("way", "CASH", "amount", "2.40", "due", TWO_COLAS))
        .expectStatus()
        .isCreated();
    final String card = id(pay(first, Map.of("way", "CARD", "due", "4.00", "tip", "1.00")));
    final String second = takeOrder(cashier);
    final String wrong = id(pay(second, Map.of("way", "CASH", "due", TWO_COLAS)));
    // Another till's payments are on its own report.
    ApiSession bar = onTill(pairTill("Bar"), STAFF_PIN);
    withKey(bar, path(takeOrder(bar)), Map.of("way", "CARD", "due", TWO_COLAS))
        .expectStatus()
        .isCreated();

    correct(manager, second, wrong, Map.of("way", "CARD")).expectStatus().isCreated();
    refund(
            manager,
            first,
            "card-machine",
            Map.of("kind", "AMOUNT", "amount", "1.50", "paymentId", card))
        .expectStatus()
        .isCreated();

    JsonNode tenders = read(manager, drawers() + "/" + session).get("tenders");
    assertThat(texts(tenders, "type")).containsExactly("CASH", "CARD");
    assertThat(texts(tenders, "sales")).containsExactly("2.40", "11.40");
    assertThat(texts(tenders, "saleCount")).containsExactly("1", "2");
    assertThat(texts(tenders, "tips")).containsExactly("0.00", "1.00");
    assertThat(texts(tenders, "refunds")).containsExactly("0.00", "1.50");
    assertThat(expected()).isEqualTo("102.40");
  }

  /** What a guest paid for a dish that then comes off counts for the rest of the order. */
  @Test
  void dishThatWasPaidAndComesOff_countsForTheRest() {
    String order = takeBig();
    JsonNode lines = order(cashier, order).get("lines");
    String cola = lines.get(0).get("lineId").asString();
    String platter = lines.get(1).get("lineId").asString();
    pay(
            order,
            Map.of(
                "way",
                "CASH",
                "items",
                List.of(Map.of("lineId", platter, "units", 1)),
                "due",
                "17.20"))
        .expectStatus()
        .isCreated();
    assertThat(order(cashier, order).get("balance").get("paid").asString()).isEqualTo("11.47");

    JsonNode less = json(change(order, true, cola, 4).expectStatus().isOk());

    // 11.80, of which 11.47 is paid.
    assertThat(less.get("balance").get("due").asString()).isEqualTo("0.33");
    List<Map<String, Object>> colas = List.of(Map.of("lineId", cola, "units", 2));
    JsonNode quote =
        json(cashier.post(path(order) + "/quote", Map.of("items", colas)).expectStatus().isOk());
    assertThat(quote.get("amount").asString()).isEqualTo("0.33");
    pay(order, Map.of("way", "CARD", "due", "0.33")).expectStatus().isCreated();
    assertThat(order(cashier, order).get("payment").asString()).isEqualTo("PAID");
  }

  /** Two people on one till and one on another, each with half of the order. */
  @RepeatedTest(3)
  void sameHalfAtTheSameMoment_isTakenOnce() {
    ApiSession bar = onTill(pairTill("Bar"), STAFF_PIN);
    openDrawer(bar, "0");
    String order = takeOrder(cashier);
    Map<String, Object> half = Map.of("way", "CASH", "amount", "3.20", "due", TWO_COLAS);

    List<CompletableFuture<Integer>> answers =
        Stream.of(cashier, manager, bar)
            .map(on ->
                CompletableFuture.supplyAsync(
                    () -> withKey(on, path(order), half).returnResult().getStatus().value()))
            .toList();

    assertThat(answers.stream().map(CompletableFuture::join))
        .containsExactlyInAnyOrder(201, 409, 409);
    assertThat(order(cashier, order).get("balance").get("due").asString()).isEqualTo("3.20");
  }

  /** A till takes the whole total while another takes a part, or staff change the dishes. */
  @RepeatedTest(3)
  void wholeAndPartAndChangeAtTheSameMoment_neverTakeTooMuch() {
    ApiSession bar = onTill(pairTill("Bar"), STAFF_PIN);
    openDrawer(bar, "0");
    String order = takeOrder(cashier);
    String cola = line(order, 0);

    Stream.<java.util.function.Supplier<ResponseSpec>>of(
            () -> payCash(cashier, order, "20"),
            () -> withKey(bar, path(order), Map.of("way", "CARD", "amount", "3", "due", TWO_COLAS)),
            () -> change(order, true, cola, 4))
        .map(act -> CompletableFuture.supplyAsync(() -> act.get().returnResult().getStatus()))
        .toList()
        .forEach(CompletableFuture::join);

    JsonNode after = order(cashier, order);
    double paid =
        after.get("tenders").valueStream().mapToDouble(row -> row.get("amount").asDouble()).sum();
    double total = after.get("totals").get("total").asDouble();
    assertThat(paid).isPositive();
    assertThat(after.get("payment").asString()).isEqualTo(paid < total ? "CASH_DUE" : "PAID");
    if (paid < total) {
      assertThat(after.get("balance").get("due").asDouble())
          .isCloseTo(total - paid, org.assertj.core.data.Offset.offset(0.001));
    } else {
      assertThat(paid).isEqualTo(total);
    }
  }

  @Test
  void retry_getsTheFirstAnswer_andTakesNothingMore() {
    String order = takeOrder(cashier);
    Map<String, Object> half = Map.of("way", "CASH", "amount", "3.20", "due", TWO_COLAS);

    JsonNode first = json(withKey(cashier, path(order), "k", half).expectStatus().isCreated());
    JsonNode again = json(withKey(cashier, path(order), "k", half).expectStatus().isCreated());

    assertThat(again).isEqualTo(first);
    assertThat(order(cashier, order).get("tenders")).hasSize(1);
    String payment = first.get("id").asString();
    Map<String, Object> back = Map.of("reason", "By card after all");
    String returns = "%s/%s/returns".formatted(path(order), payment);
    JsonNode given = json(withKey(boss, returns, "b", back).expectStatus().isCreated());
    assertThat(json(withKey(boss, returns, "b", back).expectStatus().isCreated())).isEqualTo(given);
    assertThat(expected()).isEqualTo("100.00");
  }

  @Test
  void request_thatMakesNoSense_isRefused() {
    String order = takeOrder(cashier);
    for (Map<String, Object> wrong :
        List.<Map<String, Object>>of(
            Map.of("way", "CASH"),
            Map.of("way", "CASH", "due", "6.40", "tip", "1.00"),
            Map.of("way", "CARD", "due", "6.40", "given", "10"),
            Map.of("way", "CUSTOM_TENDER", "due", "6.40"),
            Map.of("way", "GRUBHUB", "due", "6.40"),
            Map.of("way", "CARD", "due", "6.40", "reference", "4242424242424242"),
            Map.of("way", "CARD", "due", "6.40", "amount", "-1"),
            Map.of("way", "CARD", "due", "6.40", "amount", "1.005"))) {
      pay(order, wrong).expectStatus().isBadRequest();
    }
    refused(pay(order, Map.of("way", "CARD", "due", "6.30")), 409, "ORDER_DUE_CHANGED");
    refused(pay(order, Map.of("way", "CASH", "due", "6.40", "given", "5")), 422, "CASH_TOO_LITTLE");
    withKey(cashier, path(UUID.randomUUID().toString()), Map.of("way", "CARD", "due", "6.40"))
        .expectStatus()
        .isNotFound();
    // No person at a till: an owner in the browser.
    withKey(owner, path(order), Map.of("way", "CARD", "due", "6.40")).expectStatus().isForbidden();
    assertThat(order(cashier, order).has("tenders")).isFalse();
  }

  @Test
  void discountOnPartPaidOrder_neverFallsBelowWhatIsPaid() {
    String order = takeOrder(cashier);
    pay(order, Map.of("way", "CARD", "amount", "6.00", "due", TWO_COLAS))
        .expectStatus()
        .isCreated();
    Map<String, String> ask = Map.of("amount", "2.00", "reason", "COMPLAINT");

    refused(
        manager.send(
            HttpMethod.PUT,
            "/api/v1/orders/%s/staff-discount".formatted(order),
            ask,
            headers -> headers.set(HttpHeaders.IF_MATCH, "*")),
        422,
        "DISCOUNT_NOT_ALLOWED");
    assertThat(order(cashier, order).get("balance").get("due").asString()).isEqualTo("0.40");
  }

  private String takeBig() {
    return json(takeOrder(
                cashier,
                Map.of("lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 2), PLATTER)))
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  private String line(String order, int index) {
    return order(cashier, order).get("lines").get(index).get("lineId").asString();
  }

  private static String path(String order) {
    return "/api/v1/orders/%s/till-payments".formatted(order);
  }

  private ResponseSpec pay(String order, Map<String, Object> body) {
    return withKey(cashier, path(order), body);
  }

  private static String id(ResponseSpec response) {
    return json(response.expectStatus().isCreated()).get("id").asString();
  }

  private ResponseSpec tip(String order, String payment, String tip) {
    return cashier.send(
        HttpMethod.PUT,
        "%s/%s/tip".formatted(path(order), payment),
        Map.of("tip", tip),
        headers -> {});
  }

  private static ResponseSpec giveBack(
      ApiSession by, String order, String payment, Map<String, Object> more) {
    Map<String, Object> body = new HashMap<>(more);
    body.put("reason", "Took a dish off");
    return withKey(by, "%s/%s/returns".formatted(path(order), payment), body);
  }

  private static ResponseSpec correct(
      ApiSession by, String order, String payment, Map<String, Object> body) {
    return withKey(by, "%s/%s/correction".formatted(path(order), payment), body);
  }

  private static ResponseSpec refund(
      ApiSession by, String order, String way, Map<String, Object> more) {
    Map<String, Object> body = new HashMap<>(more);
    body.put("reason", "Cold food");
    return withKey(by, "/api/v1/orders/%s/%s-refunds".formatted(order, way), body);
  }

  /** The order with that many colas and nothing else. */
  private ResponseSpec change(String order, boolean alsoPaid, String cola, int colas) {
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "FOR_HERE");
    body.put("lines", List.of(Map.of("lineId", cola, "quantity", colas)));
    body.put("takeOffReason", "Guest changed their mind");
    if (alsoPaid) {
      body.put("alsoPaid", true);
    }
    return cashier.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private String expected() {
    return read(manager, drawers() + "/" + session).get("expected").asString();
  }

  private JsonNode report() {
    return read(owner, "/api/v1/orders/analytics/summary").get("currencies").get(0);
  }

  private static List<String> texts(JsonNode rows, String field) {
    return rows.valueStream().map(row -> row.get(field).asString()).toList();
  }
}

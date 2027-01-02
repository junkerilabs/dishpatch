package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Someone calls ahead, the kitchen cooks, the order changes, and they pay when they come. */
class StaffOrderChangeE2eIT extends TillE2eTest {

  private static final Map<String, Object> PLATTER =
      Map.of(
          "customItem",
          Map.of("name", "Party platter", "price", "10.00"),
          "quantity",
          1,
          "specialInstructions",
          "extra spicy");

  @BeforeEach
  void letStaffTakeDishesOff() {
    takeOffWithoutManager();
  }

  @Test
  void changedOrder_isRepricedAndTellsWhatChanged() {
    String order = takeOrder(cashier);
    String cola = read(order).get("lines").get(0).get("lineId").asString();

    JsonNode changed =
        json(
            change(
                    order,
                    Map.of(
                        "fulfillment",
                        "PICKUP",
                        "label",
                        "Sara",
                        "guest",
                        Map.of("name", "Sara Lee"),
                        "lines",
                        List.of(
                            Map.of("lineId", cola, "quantity", 3, "specialInstructions", "no ice"),
                            PLATTER)))
                .expectStatus()
                .isOk());

    // 3 x 2.50 and 10.00, 8% tax and the 1.00 restaurant fee.
    assertThat(changed.get("totals").get("subtotal").asString()).isEqualTo("17.50");
    assertThat(changed.get("totals").get("tax").asString()).isEqualTo("1.40");
    assertThat(changed.get("totals").get("total").asString()).isEqualTo("19.90");
    assertThat(changed.get("fulfillment").asString()).isEqualTo("PICKUP");
    assertThat(changed.get("label").asString()).isEqualTo("Sara");
    assertThat(changed.get("customer").get("name").asString()).isEqualTo("Sara Lee");
    assertThat(changed.has("removedLines")).isFalse();
    JsonNode kept = changed.get("lines").get(0);
    assertThat(kept.get("lineId").asString()).isEqualTo(cola);
    assertThat(kept.get("change").asString()).isEqualTo("CHANGED");
    assertThat(kept.get("quantityBefore").asInt()).isEqualTo(2);
    assertThat(kept.get("specialInstructions").asString()).isEqualTo("no ice");
    JsonNode added = changed.get("lines").get(1);
    assertThat(added.get("itemName").asString()).isEqualTo("Party platter");
    assertThat(added.has("itemId")).isFalse();
    assertThat(added.get("change").asString()).isEqualTo("ADDED");

    // Read back from the database, and by the kitchen.
    assertThat(read(order)).isEqualTo(changed);
    JsonNode ticket = ticket(order);
    assertThat(ticket.get("changedAt")).isEqualTo(changed.get("changedAt"));
    assertThat(names(ticket.get("lines"))).containsExactly("Cola", "Party platter");
    assertThat(ticket.get("lines").get(1).get("change").asString()).isEqualTo("ADDED");

    // Taking the colas off leaves them in the last change only.
    String platter = added.get("lineId").asString();
    JsonNode without =
        json(
            change(
                    order,
                    Map.of(
                        "fulfillment",
                        "PICKUP",
                        "lines",
                        List.of(
                            Map.of(
                                "lineId",
                                platter,
                                "quantity",
                                1,
                                "specialInstructions",
                                "extra spicy"))))
                .expectStatus()
                .isOk());
    assertThat(without.get("totals").get("total").asString()).isEqualTo("11.80");
    assertThat(names(without.get("lines"))).containsExactly("Party platter");
    assertThat(without.get("lines").get(0).has("change")).isFalse();
    assertThat(names(without.get("removedLines"))).containsExactly("Cola");
    assertThat(without.get("removedLines").get(0).get("quantity").asInt()).isEqualTo(3);
    assertThat(without.has("label")).isFalse();
    assertThat(without.get("customer").get("name").asString()).isEqualTo("Sara Lee");
    assertThat(names(ticket(order).get("removedLines"))).containsExactly("Cola");

    // A line's number is never used twice, so another can still be added.
    change(order, both(platter)).expectStatus().isOk();

    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    """
                    SELECT detail FROM audit_events
                     WHERE action = 'ORDER_CHANGED_AT_TILL' AND target_id = :order
                     ORDER BY created_at
                    """)
                .param("order", order)
                .query(String.class)
                .list())
        .first()
        .asString()
        .contains("6.40 to 19.90 USD", "3 x Cola, was 2", "added 1 x Party platter");
  }

  @Test
  void dishAddedAfterTheKitchenFinished_bringsTheTicketBack() {
    String order = takeOrder(cashier);
    String tickets = "/api/v1/locations/%s/kitchen-tickets".formatted(location);
    cashier.post("%s/%s/bump".formatted(tickets, order), Map.of()).expectStatus().is2xxSuccessful();
    assertThat(names(json(cashier.get(tickets).expectStatus().isOk()))).isEmpty();
    String cola = read(order).get("lines").get(0).get("lineId").asString();

    change(
            order,
            Map.of(
                "fulfillment",
                "FOR_HERE",
                "lines",
                List.of(Map.of("lineId", cola, "quantity", 2), PLATTER)))
        .expectStatus()
        .isOk();

    JsonNode ticket = ticket(order);
    assertThat(ticket.get("lines").get(0).get("done").asBoolean()).isTrue();
    assertThat(ticket.get("lines").get(1).get("done").asBoolean()).isFalse();
  }

  @Test
  void staffDiscount_isWorkedOutAgain() {
    limit("10");
    String order = takeOrder(cashier);
    discount(cashier, order, Map.of("percent", "10", "reason", "REGULAR_GUEST"));

    JsonNode changed = json(change(order, dishes(PLATTER)).expectStatus().isOk());

    assertThat(changed.get("staffDiscount").get("amount").asString()).isEqualTo("1.00");
    assertThat(changed.get("staffDiscount").has("limitedFrom")).isFalse();
    // 9.00, 0.72 tax and the fee.
    assertThat(changed.get("totals").get("total").asString()).isEqualTo("10.72");
  }

  /** The manager agreed to 2.50, half of two colas, and not to half of what comes after. */
  @Test
  void percentThatNeededManager_growsOnlyWhenManagerChangesTheOrder() {
    String order = takeOrder(cashier);
    String approval = approval(cashier, "DISCOUNT", Map.of("orderId", order, "amount", "2.50"));
    discount(
        cashier, order, Map.of("percent", "50", "reason", "COMPLAINT", "approvalId", approval));
    Map<String, Object> colas = Map.of("lineId", firstLine(order), "quantity", 2);

    JsonNode grown = json(change(order, dishes(colas, PLATTER)).expectStatus().isOk());

    assertThat(grown.get("totals").get("subtotal").asString()).isEqualTo("15.00");
    assertThat(grown.get("totals").get("discount").asString()).isEqualTo("2.50");
    JsonNode discount = grown.get("staffDiscount");
    assertThat(discount.get("amount").asString()).isEqualTo("2.50");
    assertThat(discount.get("percent").asString()).isEqualTo("50.00");
    assertThat(discount.get("limitedFrom").asString()).isEqualTo("7.50");
    assertThat(read(order).get("staffDiscount").has("limitedFrom")).isFalse();
    assertThat(changeDetail()).endsWith("; discount kept to 2.50, not 7.50");

    JsonNode byManager =
        json(change(manager, order, dishes(colas, PLATTER), etag(order)).expectStatus().isOk());
    assertThat(byManager.get("staffDiscount").get("amount").asString()).isEqualTo("7.50");
    assertThat(byManager.get("staffDiscount").has("limitedFrom")).isFalse();
  }

  /** 3.00 is a fifth of 15.00, which staff may give, and more than half of what is left. */
  @Test
  void amountWithinTheLimit_shrinksWithTheOrder() {
    limit("20");
    String order = takeOrder(cashier);
    Map<String, Object> colas = Map.of("lineId", firstLine(order), "quantity", 2);
    change(order, dishes(colas, PLATTER)).expectStatus().isOk();
    discount(cashier, order, Map.of("amount", "3.00", "reason", "LONG_WAIT"));

    JsonNode shrunk = json(change(order, dishes(colas)).expectStatus().isOk());

    assertThat(shrunk.get("staffDiscount").get("amount").asString()).isEqualTo("1.00");
    assertThat(shrunk.get("staffDiscount").get("limitedFrom").asString()).isEqualTo("3.00");
    // 4.00, 0.32 tax and the fee.
    assertThat(shrunk.get("totals").get("total").asString()).isEqualTo("5.32");
  }

  @Test
  void amountThatManagerApproved_staysWhenDishesComeOff() {
    limit("20");
    String order = takeOrder(cashier);
    Map<String, Object> colas = Map.of("lineId", firstLine(order), "quantity", 2);
    change(order, dishes(colas, PLATTER)).expectStatus().isOk();
    String approval = approval(cashier, "DISCOUNT", Map.of("orderId", order, "amount", "4.00"));
    discount(
        cashier, order, Map.of("amount", "4.00", "reason", "COMPLAINT", "approvalId", approval));

    JsonNode left = json(change(order, dishes(colas)).expectStatus().isOk());

    assertThat(left.get("staffDiscount").get("amount").asString()).isEqualTo("4.00");
    assertThat(left.get("staffDiscount").has("limitedFrom")).isFalse();
  }

  @Test
  void change_isRefusedWhenStaleWrongOrPaid() {
    String order = takeOrder(cashier);
    final String cola = read(order).get("lines").get(0).get("lineId").asString();
    final Map<String, Object> one =
        Map.of("fulfillment", "FOR_HERE", "lines", List.of(Map.of("lineId", cola, "quantity", 1)));
    final String old = etag(order);
    change(order, one).expectStatus().isOk();
    change(order, one, old).expectStatus().isEqualTo(412);
    cashier.send(HttpMethod.PUT, path(order), one, headers -> {}).expectStatus().isEqualTo(428);
    change(
            order,
            Map.of(
                "fulfillment",
                "FOR_HERE",
                "lines",
                List.of(Map.of("lineId", UUID.randomUUID(), "quantity", 1))))
        .expectStatus()
        .isBadRequest();
    change(order, Map.of("fulfillment", "FOR_HERE", "lines", List.of()))
        .expectStatus()
        .isBadRequest();
    // Another restaurant's staff, or none of this location's, find no such order.
    cashier
        .send(
            HttpMethod.PUT,
            path(UUID.randomUUID().toString()),
            one,
            headers -> headers.set(HttpHeaders.IF_MATCH, old))
        .expectStatus()
        .isNotFound();

    payCard(cashier, order, Map.of()).expectStatus().isCreated();
    assertThat(code(change(order, one).expectStatus().isEqualTo(422)))
        .isEqualTo("ORDER_NOT_CHANGEABLE");
  }

  @Test
  void customItem_isSoldAtTillsOnlyAndCountsInReports() {
    Map<String, Object> order =
        Map.of("lines", List.of(PLATTER, Map.of("itemId", menu.colaId(), "quantity", 1)));
    JsonNode placed = json(takeOrder(cashier, order).expectStatus().isCreated());

    assertThat(placed.get("totals").get("total").asString()).isEqualTo("14.50");
    assertThat(placed.get("lines").get(0).get("specialInstructions").asString())
        .isEqualTo("extra spicy");
    assertThat(names(ticket(placed.get("id").asString()).get("lines")))
        .containsExactly("Party platter", "Cola");
    assertThat(code(takeOrder(owner, order).expectStatus().isEqualTo(422)))
        .isEqualTo("CUSTOM_ITEM_NOT_AT_TILL");
    for (Object wrong :
        List.of(
            Map.of("customItem", Map.of("name", " ", "price", "1.00"), "quantity", 1),
            Map.of("customItem", Map.of("name", "Free", "price", "0"), "quantity", 1),
            Map.of("customItem", Map.of("name", "Cents", "price", "1.005"), "quantity", 1),
            Map.of("customItem", Map.of("name", "Dear", "price", "10000"), "quantity", 1),
            Map.of("quantity", 1))) {
      takeOrder(cashier, Map.of("lines", List.of(wrong))).expectStatus().isBadRequest();
    }
    // The website has no such thing.
    Map<String, Object> online = new HashMap<>(order);
    online.put("fulfillment", "PICKUP");
    online.put("paymentMethod", "CASH_ON_PICKUP");
    online.put("guest", Map.of("name", "Ana", "email", "ana@example.com", "phone", "+15125550199"));
    browser(tenant)
        .send(
            HttpMethod.POST,
            "/api/v1/locations/%s/orders".formatted(location),
            online,
            headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()))
        .expectStatus()
        .isBadRequest();

    JsonNode report = json(owner.get("/api/v1/orders/analytics/summary").expectStatus().isOk());
    assertThat(report.toString()).contains("Party platter");
  }

  @Test
  void cardOnTheRestaurantsMachine_paysTheOrderWithoutDrawer() {
    String order = takeOrder(cashier);
    payCard(cashier, order, Map.of("reference", "4242424242424242")).expectStatus().isBadRequest();

    JsonNode paid =
        json(payCard(cashier, order, Map.of("reference", "4242")).expectStatus().isCreated());

    assertThat(paid.get("amount").asString()).isEqualTo(TWO_COLAS);
    JsonNode after = read(order);
    assertThat(after.get("payment").asString()).isEqualTo("PAID");
    assertThat(after.get("paymentMethod").asString()).isEqualTo("CARD_AT_TILL");
    JsonNode tender = after.get("tenders").get(0);
    assertThat(tender.get("type").asString()).isEqualTo("CARD");
    assertThat(tender.get("reference").asString()).isEqualTo("4242");
    assertThat(tender.has("drawerSessionId")).isFalse();
    assertThat(code(payCard(cashier, order, Map.of()).expectStatus().isEqualTo(409)))
        .isEqualTo("ORDER_ALREADY_PAID");

    // It goes back on the machine, not in cash and not through Stripe.
    final String session = openDrawer(cashier, "50.00").get("id").asString();
    assertThat(code(refundCash(manager, order, "1.00").expectStatus().isEqualTo(422)))
        .isEqualTo("REFUND_NOT_REFUNDABLE");
    assertThat(
            code(
                withKey(
                        owner,
                        "/api/v1/orders/%s/refunds".formatted(order),
                        Map.of("kind", "FULL", "reason", "Cold food"))
                    .expectStatus()
                    .isEqualTo(422)))
        .isEqualTo("REFUND_NOT_REFUNDABLE");
    String refunds = "/api/v1/orders/%s/card-machine-refunds".formatted(order);
    withKey(cashier, refunds, Map.of("kind", "FULL", "reason", "Cold food"))
        .expectStatus()
        .isForbidden();
    // Managers keep their refund limit: 2.00 in the tests.
    refused(
        withKey(manager, refunds, Map.of("kind", "FULL", "reason", "Cold food")),
        403,
        "REFUND_NEEDS_OWNER");
    personWithPin(Role.OWNER, "7306");
    JsonNode refund =
        json(
            withKey(onTill(till, "7306"), refunds, Map.of("kind", "FULL", "reason", "Cold food"))
                .expectStatus()
                .isCreated());
    assertThat(refund.get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(read(order).get("payment").asString()).isEqualTo("REFUNDED");
    assertThat(read(order).get("tenders").get(1).get("type").asString()).isEqualTo("CARD");
    assertThat(read(manager, drawers() + "/" + session).get("expected").asString())
        .isEqualTo("50.00");
  }

  @Test
  void deliveryService_paysTheOrder_andHasItsOwnLineInTheReport() {
    final String session = openDrawer(cashier, "50.00").get("id").asString();
    for (String service : List.of("GRUBHUB", "DOORDASH", "UBER_EATS")) {
      String order = takeOrder(cashier);
      Map<String, Object> body = Map.of("service", service, "reference", "#8F3A-21C7");

      JsonNode paid = json(payService(cashier, order, body).expectStatus().isCreated());

      assertThat(paid.get("type").asString()).isEqualTo(service);
      assertThat(paid.get("amount").asString()).isEqualTo(TWO_COLAS);
      JsonNode after = read(order);
      assertThat(after.get("payment").asString()).isEqualTo("PAID");
      assertThat(after.get("paymentMethod").asString()).isEqualTo(service);
      JsonNode tender = after.get("tenders").get(0);
      assertThat(tender.get("type").asString()).isEqualTo(service);
      assertThat(tender.get("reference").asString()).isEqualTo("#8F3A-21C7");
      assertThat(tender.has("drawerSessionId")).isFalse();
      assertThat(code(payService(cashier, order, body).expectStatus().isEqualTo(409)))
          .isEqualTo("ORDER_ALREADY_PAID");
    }
    assertThat(read(manager, drawers() + "/" + session).get("expected").asString())
        .isEqualTo("50.00");

    JsonNode report =
        json(owner.get("/api/v1/orders/analytics/summary").expectStatus().isOk())
            .get("currencies")
            .get(0);
    assertThat(report.get("byPaymentMethod").valueStream())
        .filteredOn(row -> row.get("orders").asInt() == 1)
        .extracting(row -> row.get("paymentMethod").asString())
        .containsExactly("GRUBHUB", "DOORDASH", "UBER_EATS");
    JsonNode totals = report.get("totals");
    assertThat(totals.get("tax").asDouble()).isPositive();
    assertThat(totals.get("deliveryServiceTax")).isEqualTo(totals.get("tax"));
  }

  @Test
  void deliveryServiceRefund_isOnlyRecorded_andOnlyForSuchAnOrder() {
    final String order = takeOrder(cashier);
    payService(cashier, order, Map.of("service", "UBER")).expectStatus().isBadRequest();
    payService(cashier, order, Map.of()).expectStatus().isBadRequest();
    payService(cashier, order, Map.of("service", "UBER_EATS")).expectStatus().isCreated();
    final Map<String, Object> dollar = Map.of("kind", "AMOUNT", "amount", "1.00", "reason", "Late");
    final String path = "/api/v1/orders/%s/".formatted(order);

    refused(withKey(manager, path + "card-machine-refunds", dollar), 422, "REFUND_NOT_REFUNDABLE");
    refused(withKey(owner, path + "refunds", dollar), 422, "REFUND_NOT_REFUNDABLE");
    withKey(cashier, path + "delivery-service-refunds", dollar).expectStatus().isForbidden();
    withKey(manager, path + "delivery-service-refunds", dollar).expectStatus().isCreated();

    JsonNode after = read(order);
    assertThat(after.get("payment").asString()).isEqualTo("PARTIALLY_REFUNDED");
    assertThat(after.get("tenders").get(1).get("type").asString()).isEqualTo("UBER_EATS");
    String byCard = takeOrder(cashier);
    payCard(cashier, byCard, Map.of()).expectStatus().isCreated();
    refused(
        withKey(manager, "/api/v1/orders/%s/delivery-service-refunds".formatted(byCard), dollar),
        422,
        "REFUND_NOT_REFUNDABLE");
  }

  @Test
  void customer_isFoundMaskedAndPutOnAnOrder() {
    takeOrder(
            cashier,
            Map.of(
                "guest",
                Map.of("name", "Sara Lee", "email", "sara@example.com", "phone", "+15125550147")))
        .expectStatus()
        .isCreated();

    for (String typed :
        List.of("sar", "LEE", "0147", "(512) 555-0147", "+1 512 555 0147", "sara@example.com")) {
      JsonNode found = json(find(cashier, typed).expectStatus().isOk());
      assertThat(found.get("customers")).as(typed).hasSize(1);
      JsonNode sara = found.get("customers").get(0);
      assertThat(sara.get("name").asString()).isEqualTo("Sara Lee");
      assertThat(sara.get("phone").asString()).isEqualTo("***0147");
      assertThat(sara.get("email").asString()).isEqualTo("s***@example.com");
      assertThat(found.get("more").asBoolean()).isFalse();
    }
    for (String typed : List.of("555", "5550", "example.com", "%%%aaa", "sara@")) {
      assertThat(json(find(cashier, typed).expectStatus().isOk()).get("customers"))
          .as(typed)
          .isEmpty();
    }
    find(cashier, "sa").expectStatus().isBadRequest();
    find(cashier, "%_%_%").expectStatus().isBadRequest();
    find(owner, "sara").expectStatus().isForbidden();

    String id =
        json(find(cashier, "sara").expectStatus().isOk())
            .get("customers")
            .get(0)
            .get("id")
            .asString();
    JsonNode placed = json(takeOrder(cashier, Map.of("customerId", id)).expectStatus().isCreated());
    assertThat(placed.get("customer").get("name").asString()).isEqualTo("Sara Lee");
    assertThat(placed.get("customer").get("phone").asString()).isEqualTo("+15125550147");
    assertThat(
            code(
                takeOrder(cashier, Map.of("customerId", UUID.randomUUID()))
                    .expectStatus()
                    .isEqualTo(422)))
        .isEqualTo("CUSTOMER_NOT_FOUND");
  }

  /** Someone on the phone leaves a name and a number, and is asked for neither the next time. */
  @Test
  void callerWithoutAnEmail_isFoundAgainByNameAndNumber() {
    String first = callAhead("Robin", "+15125550199");
    callAhead("Robin Hale", "+15125550199");
    callAhead("Kim Pham", "+15125550100");

    for (String typed :
        List.of("hal", "ROBIN", "0199", "(512) 555-0199", "+1 512 555 0199", "5125550199")) {
      JsonNode found = json(find(cashier, typed).expectStatus().isOk()).get("customers");
      assertThat(found).as(typed).hasSize(1);
      JsonNode robin = found.get(0);
      assertThat(robin.get("id").asString()).isEqualTo(first);
      assertThat(robin.get("name").asString()).isEqualTo("Robin Hale");
      assertThat(robin.get("phone").asString()).isEqualTo("***0199");
      assertThat(robin.has("email")).isFalse();
    }
    assertThat(json(find(cashier, "55501").expectStatus().isOk()).get("customers")).isEmpty();

    JsonNode placed =
        json(takeOrder(cashier, Map.of("customerId", first)).expectStatus().isCreated());
    assertThat(placed.get("customer").get("name").asString()).isEqualTo("Robin Hale");
    assertThat(placed.get("customer").get("phone").asString()).isEqualTo("+15125550199");
    assertThat(placed.get("customer").has("email")).isFalse();
    // Managers see people by their email, as before.
    assertThat(json(owner.get("/api/v1/admin/customers").expectStatus().isOk()).get("customers"))
        .isEmpty();
  }

  @Test
  void callerAndGuestWithAnEmail_areFoundTogetherTheLatestFirst() {
    callAhead("Robin Hale", "+15125550199");
    takeOrder(cashier, Map.of("guest", Map.of("name", "Robin Diaz", "email", "robin@example.com")))
        .expectStatus()
        .isCreated();

    assertThat(json(find(cashier, "robin").expectStatus().isOk()).get("customers"))
        .extracting(person -> person.get("name").asString())
        .containsExactly("Robin Diaz", "Robin Hale");
  }

  @Test
  void till_readsWhatTheServerCanDo() {
    ApiSession device = browser(tenant);
    device
        .post("/api/v1/auth/device", Map.of("credential", till.credential()))
        .expectStatus()
        .isOk();
    assertThat(json(device.get("/api/v1/device").expectStatus().isOk()).get("features"))
        .extracting(JsonNode::asString)
        .containsExactly(
            "CHANGE_ORDERS",
            "CUSTOM_ITEMS",
            "CARD_MACHINE_PAYMENTS",
            "CUSTOMER_SEARCH",
            "OFFLINE_ORDERS",
            "ORDER_EVENTS",
            "EMAIL_RECEIPTS",
            "DEVICE_SETTINGS",
            "DELIVERY_SERVICE_PAYMENTS",
            "CUSTOM_TENDERS",
            "EXTERNAL_ORDERS",
            "KITCHEN_RECEIPTS",
            "UNDO_STATUS",
            "TABLE_SERVICE",
            "OTHER_TILL_ORDERS",
            "TIME_CLOCK",
            "TILL_NUMBERS",
            "PART_PAYMENTS",
            "CALLER_ID",
            "DELIVERY_ORDERS",
            "CUSTOMER_ORDERS",
            "PAUSE_ONLINE_ORDERS",
            "EMAIL_RECEIPT_TO",
            "DAY_SALES",
            "REOPEN_DRAWER",
            "REPEATS_AND_WITHOUT",
            "LINE_DISCOUNTS",
            "TAX_EXEMPTIONS",
            "REWARDS",
            "GIFT_CARDS",
            "CARD_READERS");
  }

  /** A manager sees to the till and its printers with their PIN; a staff member only looks. */
  @Test
  void manager_unpairsTheTillTheyAreOn() {
    cashier.get("/api/v1/locations/%s/printers".formatted(location)).expectStatus().isOk();
    unpair(cashier).expectStatus().isForbidden();
    // Signed in with a password they are on no till.
    unpair(owner).expectStatus().isNotFound();

    unpair(manager).expectStatus().isNoContent();

    cashier.get("/api/v1/orders").expectStatus().isUnauthorized();
  }

  private String callAhead(String name, String phone) {
    return json(takeOrder(cashier, Map.of("guest", Map.of("name", name, "phone", phone)))
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  private static ResponseSpec unpair(ApiSession by) {
    return by.send(HttpMethod.DELETE, "/api/v1/device", null, headers -> {});
  }

  private Map<String, Object> both(String line) {
    return Map.of(
        "fulfillment",
        "PICKUP",
        "lines",
        List.of(
            Map.of("lineId", line, "quantity", 1), Map.of("itemId", menu.colaId(), "quantity", 1)));
  }

  private ResponseSpec find(ApiSession by, String typed) {
    return by.post(
        "/api/v1/locations/%s/customer-searches".formatted(location), Map.of("search", typed));
  }

  private static ResponseSpec payService(ApiSession by, String order, Map<String, Object> body) {
    return withKey(by, "/api/v1/orders/%s/delivery-service-payments".formatted(order), body);
  }

  private static ResponseSpec payCard(ApiSession by, String order, Map<String, Object> body) {
    return withKey(by, "/api/v1/orders/%s/card-machine-payments".formatted(order), body);
  }

  private ResponseSpec change(String order, Map<String, Object> body) {
    return change(order, body, etag(order));
  }

  private ResponseSpec change(String order, Map<String, Object> body, String version) {
    return change(cashier, order, body, version);
  }

  private static ResponseSpec change(
      ApiSession by, String order, Map<String, Object> body, String version) {
    // The kitchen has these orders; TakeOffDishE2eIT is about what that asks for.
    Map<String, Object> saying = new HashMap<>(body);
    saying.put("takeOffReason", "Guest changed their mind");
    return by.send(
        HttpMethod.PUT, path(order), saying, headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  /** The order with these dishes and no others. */
  @SafeVarargs
  private static Map<String, Object> dishes(Map<String, Object>... lines) {
    return Map.of("fulfillment", "FOR_HERE", "lines", List.of(lines));
  }

  private String firstLine(String order) {
    return read(order).get("lines").get(0).get("lineId").asString();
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

  private static void discount(ApiSession by, String order, Map<String, Object> body) {
    by.send(
            HttpMethod.PUT,
            "/api/v1/orders/%s/staff-discount".formatted(order),
            body,
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
  }

  /** What the audit log says about the last change. */
  private String changeDetail() {
    return schemaOwner
        .jdbc()
        .sql(
            """
            select detail from audit_events
             where tenant_id = :tenantId and action = 'ORDER_CHANGED_AT_TILL'
             order by created_at desc limit 1
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .single();
  }

  private static String code(ResponseSpec refused) {
    return json(refused).get("code").asString();
  }

  private static String path(String order) {
    return "/api/v1/orders/%s/staff-order".formatted(order);
  }

  private JsonNode read(String order) {
    return json(cashier.get("/api/v1/orders/%s".formatted(order)).expectStatus().isOk());
  }

  private String etag(String order) {
    return cashier
        .get("/api/v1/orders/%s".formatted(order))
        .returnResult(String.class)
        .getResponseHeaders()
        .getETag();
  }

  private JsonNode ticket(String order) {
    JsonNode tickets =
        json(
            cashier
                .get("/api/v1/locations/%s/kitchen-tickets".formatted(location))
                .expectStatus()
                .isOk());
    return StreamSupport.stream(tickets.spliterator(), false)
        .filter(ticket -> ticket.get("orderId").asString().equals(order))
        .findFirst()
        .orElseThrow();
  }

  private static List<String> names(JsonNode lines) {
    return StreamSupport.stream(lines.spliterator(), false)
        .map(line -> line.get("itemName").asString())
        .toList();
  }
}

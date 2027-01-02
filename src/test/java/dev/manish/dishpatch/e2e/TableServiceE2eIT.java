package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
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

/** Guests sit down, and their dishes reach the kitchen course by course (KAN-485, KAN-486). */
class TableServiceE2eIT extends TillE2eTest {

  private String tableSeven;
  private String patio;
  private String starters;
  private String mains;

  @BeforeEach
  void setTables() {
    JsonNode setup =
        json(
            changeSetup(
                    manager(),
                    "\"0\"",
                    setup(
                        true,
                        List.of(
                            room("Dining room", table("7", 4), table("8", 2)),
                            room("Patio", table("Swing", 6))),
                        List.of(course("Starters"), course("Mains"))))
                .expectStatus()
                .isOk());
    tableSeven = setup.at("/rooms/0/tables/0/id").asString();
    patio = setup.at("/rooms/1/tables/0/id").asString();
    starters = setup.at("/courses/0/id").asString();
    mains = setup.at("/courses/1/id").asString();
  }

  @Test
  void setup_isOffUntilManagerTurnsItOn_andKeepsWhatStays() {
    UUID other = saveLocation("second-street");
    JsonNode untouched = read(owner, "/api/v1/locations/%s/dining-setup".formatted(other));
    assertThat(untouched.get("tablesOn").asBoolean()).isFalse();
    assertThat(untouched.get("rooms")).isEmpty();

    JsonNode read = read(cashier, setupPath());
    assertThat(read.get("tablesOn").asBoolean()).isTrue();
    assertThat(names(read.get("rooms"), "name")).containsExactly("Dining room", "Patio");
    assertThat(read.at("/rooms/0/tables/0/shape").asString()).isEqualTo("SQUARE");

    Map<String, Object> seven = new HashMap<>(table("7A", 5));
    seven.putAll(Map.of("id", tableSeven, "shape", "ROUND", "x", 20, "y", 80));
    JsonNode changed =
        json(
            changeSetup(
                    manager(),
                    "\"1\"",
                    setup(
                        true,
                        List.of(room("Hall", seven)),
                        List.of(Map.of("id", mains, "name", "Mains", "categoryIds", List.of()))))
                .expectStatus()
                .isOk());
    assertThat(changed.at("/rooms/0/tables/0/id").asString()).isEqualTo(tableSeven);
    assertThat(changed.at("/rooms/0/tables/0/shape").asString()).isEqualTo("ROUND");
    assertThat(changed.at("/rooms/0/tables/0/x").asInt()).isEqualTo(20);
    assertThat(names(changed.get("courses"), "id")).containsExactly(mains);
  }

  /** An admin from before sizes sends none, and its save must not undo them. */
  @Test
  void sizes_areUsualUntilSet_andStayWhenSaveLeavesThemOut() {
    JsonNode before = read(cashier, setupPath());
    assertThat(sizeOf(before.at("/rooms/0"))).containsExactly(100, 100);
    assertThat(sizeOf(before.at("/rooms/0/tables/0"))).containsExactly(100, 100);

    Map<String, Object> seven = new HashMap<>(table("7", 4));
    seven.putAll(Map.of("id", tableSeven, "width", 150, "height", 50));
    Map<String, Object> swing = new HashMap<>(table("Swing", 6));
    swing.put("id", patio);
    Map<String, Object> hall = new HashMap<>(room("Hall", seven, table("9", 2)));
    hall.putAll(Map.of("width", 200, "height", 130));
    JsonNode sized =
        json(
            changeSetup(
                    manager(), "\"1\"", setup(true, List.of(hall, room("Patio", swing)), List.of()))
                .expectStatus()
                .isOk());
    assertThat(sizeOf(sized.at("/rooms/0"))).containsExactly(200, 130);
    assertThat(sizeOf(sized.at("/rooms/0/tables/0"))).containsExactly(150, 50);
    assertThat(sizeOf(sized.at("/rooms/0/tables/1"))).containsExactly(100, 100);
    assertThat(sizeOf(sized.at("/rooms/1"))).containsExactly(100, 100);

    List.of("width", "height").forEach(seven::remove);
    changeSetup(manager(), "\"2\"", setup(true, List.of(room("Great hall", seven)), List.of()))
        .expectStatus()
        .isOk();
    JsonNode kept = read(cashier, setupPath());
    assertThat(sizeOf(kept.at("/rooms/0"))).containsExactly(200, 130);
    assertThat(sizeOf(kept.at("/rooms/0/tables/0"))).containsExactly(150, 50);

    for (Map<String, Integer> wrong :
        List.of(
            Map.of("width", 49, "height", 100),
            Map.of("width", 100, "height", 301),
            Map.of("width", 100))) {
      Map<String, Object> table = new HashMap<>(table("1", 2));
      table.putAll(wrong);
      Map<String, Object> room = new HashMap<>(room("A", table("1", 2)));
      room.putAll(wrong);
      for (Map<String, Object> refused : List.of(room("A", table), room)) {
        refused(
            changeSetup(manager(), "\"3\"", setup(true, List.of(refused), List.of())),
            400,
            "VALIDATION_FAILED");
      }
    }
  }

  @Test
  void setup_thatCannotWork_isRefused() {
    List<Map<String, Object>> none = List.of();
    refused(
        changeSetup(
            manager(),
            "\"1\"",
            setup(true, List.of(room("A", table("1", 2)), room("B", table(" 1 ", 2))), none)),
        422,
        "DINING_SETUP_INVALID");
    refused(
        changeSetup(
            manager(),
            "\"1\"",
            setup(
                true,
                List.of(),
                List.of(
                    Map.of("name", "X", "categoryIds", List.of(UUID.randomUUID().toString()))))),
        422,
        "DINING_SETUP_INVALID");
    Map<String, Object> strange = new HashMap<>(table("1", 2));
    strange.put("id", UUID.randomUUID().toString());
    refused(
        changeSetup(manager(), "\"1\"", setup(true, List.of(room("A", strange)), none)),
        422,
        "DINING_SETUP_INVALID");
    refused(
        changeSetup(manager(), "\"0\"", setup(false, List.of(), none)), 412, "PRECONDITION_FAILED");
    changeSetup(cashier, "\"1\"", setup(false, List.of(), none)).expectStatus().isForbidden();
  }

  @Test
  void orderAtTable_showsItEverywhere_alsoToScreensThatKnowNoTables() {
    String order = dinner();

    JsonNode read = order(cashier, order);
    assertThat(read.at("/table/id").asString()).isEqualTo(tableSeven);
    assertThat(read.at("/table/name").asString()).isEqualTo("7");
    assertThat(read.get("guests").asInt()).isEqualTo(4);
    assertThat(read.get("label").asString()).isEqualTo("Table 7");
    assertThat(read.at("/lines/0/seat").asInt()).isEqualTo(2);

    JsonNode listed =
        read(cashier, "/api/v1/orders?locationId=%s&status=CONFIRMED".formatted(location))
            .get("orders")
            .get(0);
    assertThat(listed.at("/table/name").asString()).isEqualTo("7");
    assertThat(listed.at("/lines/1/held").asBoolean()).isTrue();

    JsonNode ticket = ticket(order);
    assertThat(ticket.at("/table/name").asString()).isEqualTo("7");
    assertThat(ticket.get("label").asString()).isEqualTo("Table 7");
    assertThat(ticket.get("guests").asInt()).isEqualTo(4);
  }

  @Test
  void heldCourse_isNotTheKitchens_untilStaffSendIt() {
    String order = dinner();

    JsonNode first = ticket(order);
    assertThat(names(first.get("lines"), "itemName")).containsExactly("Soup");
    assertThat(names(first.get("waitingLines"), "itemName")).containsExactly("Steak");
    refused(move(cashier, order, Map.of("status", "READY")), 422, "ORDER_COURSE_HELD");

    // Expo clears the soup. The order is not ready, and the steak is still to come.
    JsonNode cleared = json(cashier.post(tickets(order, "bump"), Map.of()).expectStatus().isOk());
    assertThat(cleared.get("status").asString()).isEqualTo("PREPARING");
    assertThat(read(cashier, tickets())).isEmpty();

    JsonNode sent = json(send(cashier, order, mains).expectStatus().isOk());
    JsonNode steak = sent.at("/lines/1");
    assertThat(steak.has("held")).isFalse();
    assertThat(steak.get("sentAt").asString()).isNotEmpty();
    assertThat(steak.get("change").asString()).isEqualTo("ADDED");

    JsonNode second = ticket(order);
    assertThat(names(second.get("lines"), "itemName")).containsExactly("Soup", "Steak");
    assertThat(second.at("/lines/0/done").asBoolean()).isTrue();
    assertThat(second.at("/lines/1/done").asBoolean()).isFalse();
    assertThat(second.at("/lines/1/course/name").asString()).isEqualTo("Mains");
    assertThat(second.has("waitingLines")).isFalse();

    // Another till pressed the same button a moment later.
    refused(send(manager, order, mains), 422, "ORDER_COURSE_NOT_HELD");

    JsonNode done = json(cashier.post(tickets(order, "bump"), Map.of()).expectStatus().isOk());
    assertThat(done.get("status").asString()).isEqualTo("READY");
  }

  /** What waits for its course just comes off; what the kitchen has takes a reason (KAN-508). */
  @Test
  void dishOfCourseThatWaits_comesOffWithoutReason() {
    String order = dinner();
    JsonNode taken = order(cashier, order);
    String soup = taken.at("/lines/0/lineId").asString();
    String steak = taken.at("/lines/1/lineId").asString();

    refused(change(order, keep(steak, 1)), 422, "TAKE_OFF_NEEDS_REASON");
    change(order, keep(soup, 1)).expectStatus().isOk();
  }

  /** A cook's own place for a ticket holds for what was on it then. */
  @Test
  void courseSentLater_queuesFromThen_alsoWhenCookHadMovedTheTicket() {
    String counter = takeOrder(cashier);
    String order = dinner();
    assertThat(names(read(cashier, tickets()), "orderId")).containsExactly(counter, order);
    cashier
        .send(HttpMethod.PUT, tickets(order, "place"), Map.of(), headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    assertThat(names(read(cashier, tickets()), "orderId")).containsExactly(order, counter);

    send(cashier, order, mains).expectStatus().isOk();

    assertThat(names(read(cashier, tickets()), "orderId")).containsExactly(counter, order);
  }

  @Test
  void orderWithNothingToMakeYet_isNotOnTheBoard() {
    String order =
        json(takeOrder(
                    cashier,
                    Map.of("tableId", tableSeven, "lines", List.of(dish("Steak", mains, true))))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    assertThat(read(cashier, tickets())).isEmpty();

    send(cashier, order, mains).expectStatus().isOk();
    assertThat(names(ticket(order).get("lines"), "itemName")).containsExactly("Steak");
  }

  /** The bill has the steak from the start, whatever the kitchen has. */
  @Test
  void changingWhatIsHeld_isNoNewsToTheKitchen_andCountsOnTheBill() {
    String order = dinner();
    JsonNode before = order(cashier, order);
    String soup = before.at("/lines/0/lineId").asString();
    String steak = before.at("/lines/1/lineId").asString();

    JsonNode more = json(change(order, keep(soup, 1), keep(steak, 2)).expectStatus().isOk());
    assertThat(more.at("/totals/subtotal").asString()).isEqualTo("48.00");
    assertThat(more.at("/lines/1/held").asBoolean()).isTrue();
    assertThat(more.at("/lines/1/seat").asInt()).isEqualTo(3);
    assertThat(more.at("/table/name").asString()).isEqualTo("7");
    assertThat(more.get("guests").asInt()).isEqualTo(4);
    assertThat(more.has("changedAt")).isFalse();
    assertThat(ticket(order).has("changedAt")).isFalse();

    JsonNode without = json(change(order, keep(soup, 1)).expectStatus().isOk());
    assertThat(names(without.get("lines"), "itemName")).containsExactly("Soup");
    assertThat(without.has("removedLines")).isFalse();
    assertThat(ticket(order).has("removedLines")).isFalse();
  }

  @Test
  void oneHeldDish_canBeSentAlone_andNothingSentIsHeldBack() {
    String order = dinner();
    JsonNode before = order(cashier, order);
    String soup = before.at("/lines/0/lineId").asString();
    String steak = before.at("/lines/1/lineId").asString();

    Map<String, Object> held = new HashMap<>(keep(soup, 1));
    held.put("held", true);
    refused(change(order, held, keep(steak, 1)), 400, "VALIDATION_FAILED");

    Map<String, Object> now = new HashMap<>(keep(steak, 1));
    now.put("held", false);
    change(order, keep(soup, 1), now).expectStatus().isOk();
    assertThat(names(ticket(order).get("lines"), "itemName")).containsExactly("Soup", "Steak");
  }

  @Test
  void guestsWhoMove_takeTheirOrderAlong_andTwoTillsDoNotOverwriteEachOther() {
    String order = dinner();

    JsonNode moved =
        json(
            seat(cashier, order, "\"1\"", Map.of("tableId", patio, "guests", 5))
                .expectStatus()
                .isOk());
    assertThat(moved.at("/table/name").asString()).isEqualTo("Swing");
    assertThat(moved.get("label").asString()).isEqualTo("Swing");
    assertThat(moved.get("guests").asInt()).isEqualTo(5);
    assertThat(ticket(order).at("/table/name").asString()).isEqualTo("Swing");

    refused(
        seat(manager, order, "\"1\"", Map.of("tableId", tableSeven)), 412, "PRECONDITION_FAILED");
    refused(
        seat(manager, order, "*", Map.of("tableId", UUID.randomUUID().toString())),
        400,
        "VALIDATION_FAILED");

    // A till that knows no tables sends the table's name back as the label.
    JsonNode line = order(cashier, order).at("/lines/0");
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "FOR_HERE");
    body.put("label", "Swing");
    body.put("lines", List.of(keep(line.get("lineId").asString(), 2)));
    changeTo(order, body).expectStatus().isOk();
    seat(cashier, order, "*", Map.of("tableId", tableSeven)).expectStatus().isOk();
    assertThat(order(cashier, order).get("label").asString()).isEqualTo("Table 7");
  }

  @Test
  void onlyGuestsWhoEatIn_sitDown() {
    takeOrder(cashier, Map.of("fulfillment", "PICKUP", "tableId", tableSeven))
        .expectStatus()
        .isBadRequest();
    String toGo =
        json(takeOrder(cashier, Map.of("fulfillment", "PICKUP")).expectStatus().isCreated())
            .get("id")
            .asString();
    refused(seat(cashier, toGo, "*", Map.of("tableId", tableSeven)), 422, "ORDER_NOT_SEATABLE");

    // Whoever takes the rest of the evening home leaves the table.
    String order = dinner();
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "PICKUP");
    body.put("lines", List.of(keep(order(cashier, order).at("/lines/0/lineId").asString(), 1)));
    assertThat(json(changeTo(order, body).expectStatus().isOk()).has("table")).isFalse();
  }

  @Test
  void aTableRemovedMeanwhile_staysOnItsOrders() {
    String order = dinner();
    changeSetup(manager(), "\"1\"", setup(true, List.of(), List.of())).expectStatus().isOk();

    assertThat(order(cashier, order).at("/table/name").asString()).isEqualTo("7");
    send(cashier, order, mains).expectStatus().isOk();
  }

  /** Two couples turn out to be one party: one check, and the kitchen cooks nothing twice. */
  @Test
  void twoChecksPutTogether_areOne_withWhatTheKitchenDid() {
    String first = dinner();
    String second = dinner();
    String secondSoup = order(cashier, second).at("/lines/0/lineId").asString();
    cashier
        .send(
            HttpMethod.PUT,
            "%s/%s/lines/%s/done".formatted(tickets(), second, secondSoup),
            Map.of("done", true),
            headers -> {})
        .expectStatus()
        .isOk();

    JsonNode both =
        json(moveLines(cashier, second, "*", Map.of("toOrderId", first)).expectStatus().isOk());
    assertThat(both.at("/from/status").asString()).isEqualTo("CANCELLED");
    assertThat(both.at("/from/joinedInto").asString()).isEqualTo(first);
    assertThat(both.at("/from/totals/total").asString()).isEqualTo("0.00");
    JsonNode joined = both.get("to");
    assertThat(joined.at("/totals/subtotal").asString()).isEqualTo("56.00");
    assertThat(joined.get("guests").asInt()).isEqualTo(8);
    assertThat(names(joined.get("lines"), "itemName"))
        .containsExactly("Soup", "Steak", "Soup", "Steak");
    // The second party's seats come after the first's four.
    assertThat(names(joined.get("lines"), "seat")).containsExactly("2", "3", "6", "7");

    assertThat(names(read(cashier, tickets()), "orderId")).containsExactly(first);
    JsonNode ticket = ticket(first);
    assertThat(names(ticket.get("lines"), "done")).containsExactly("false", "true");
    assertThat(names(ticket.get("waitingLines"), "itemName")).containsExactly("Steak", "Steak");
    assertThat(ticket.at("/lines/1").has("change")).isFalse();

    json(send(cashier, first, mains).expectStatus().isOk());
    assertThat(ticket(first).get("lines")).hasSize(4);
    refused(
        moveLines(cashier, second, "*", Map.of("toOrderId", first)), 422, "ORDER_NOT_CHANGEABLE");
  }

  /** One guest of four pays alone, and another takes over a dish that was typed on that check. */
  @Test
  void dishesMoveToTheirOwnCheck_andBetweenChecks() {
    String order = dinner();
    JsonNode before = order(cashier, order);
    String soup = before.at("/lines/0/lineId").asString();
    String steak = before.at("/lines/1/lineId").asString();
    change(order, keep(soup, 3), keep(steak, 1)).expectStatus().isOk();

    JsonNode split =
        json(
            moveLines(cashier, order, "*", Map.of("lines", List.of(keep(soup, 1), keep(steak, 1))))
                .expectStatus()
                .isOk());
    JsonNode own = split.get("to");
    assertThat(own.get("orderNumber")).isNotEqualTo(split.at("/from/orderNumber"));
    assertThat(own.at("/table/name").asString()).isEqualTo("7");
    assertThat(own.get("status").asString()).isEqualTo("CONFIRMED");
    assertThat(own.at("/totals/subtotal").asString()).isEqualTo("28.00");
    assertThat(own.at("/totals/restaurantFee").asString()).isEqualTo("0.00");
    assertThat(own.at("/lines/1/seat").asInt()).isEqualTo(3);
    assertThat(own.at("/lines/1/held").asBoolean()).isTrue();
    assertThat(split.at("/from/totals/subtotal").asString()).isEqualTo("16.00");
    assertThat(split.at("/from/lines/0/quantity").asInt()).isEqualTo(2);

    String other = own.get("id").asString();
    JsonNode back =
        json(
            moveLines(
                    cashier,
                    order,
                    "*",
                    Map.of("toOrderId", other, "lines", List.of(keep(soup, 1))))
                .expectStatus()
                .isOk());
    assertThat(back.at("/to/lines")).hasSize(3);
    assertThat(back.at("/to/lines/2").has("seat")).isFalse();
    assertThat(back.at("/from/lines/0/quantity").asInt()).isEqualTo(1);
  }

  @Test
  void dishesThatCannotGo_stay() {
    String order = dinner();
    String soup = order(cashier, order).at("/lines/0/lineId").asString();
    refused(
        moveLines(cashier, order, "*", Map.of("lines", List.of(keep(soup, 2)))),
        400,
        "VALIDATION_FAILED");
    moveLines(cashier, order, "*", Map.of()).expectStatus().isBadRequest();
    refused(moveLines(cashier, order, "*", Map.of("toOrderId", order)), 422, "ORDER_NOT_JOINABLE");
    refused(
        moveLines(cashier, order, "*", Map.of("toOrderId", UUID.randomUUID().toString())),
        404,
        "ORDER_NOT_FOUND");
    String toGo =
        json(takeOrder(cashier, Map.of("fulfillment", "PICKUP")).expectStatus().isCreated())
            .get("id")
            .asString();
    refused(moveLines(cashier, order, "*", Map.of("toOrderId", toGo)), 422, "ORDER_NOT_JOINABLE");
    refused(
        moveLines(cashier, order, "\"9\"", Map.of("lines", List.of(keep(soup, 1)))),
        412,
        "PRECONDITION_FAILED");
    assertThat(order(cashier, order).get("lines")).hasSize(2);
  }

  @Test
  void largeGroup_isChargedForService_untilManagerTakesItOff() {
    chargeService(Map.of("percent", "18", "fromGuests", 6));
    String order = dinner();
    assertThat(order(cashier, order).has("serviceCharge")).isFalse();

    JsonNode six = json(count(order, 6).expectStatus().isOk());
    assertThat(six.at("/serviceCharge/origin").asString()).isEqualTo("GUESTS");
    assertThat(six.at("/totals/serviceCharge").asString()).isEqualTo("5.04");
    assertThat(six.at("/totals/tax")).isEqualTo(order(cashier, dinner()).at("/totals/tax"));
    assertThat(amount(six, "total"))
        .isEqualByComparingTo(
            amount(six, "subtotal")
                .add(amount(six, "tax"))
                .add(amount(six, "restaurantFee"))
                .add(amount(six, "serviceCharge")));
    JsonNode five = json(count(order, 5).expectStatus().isOk());
    assertThat(five.has("serviceCharge")).isFalse();
    assertThat(five.at("/totals/serviceCharge").asString()).isEqualTo("0.00");
    json(count(order, 7).expectStatus().isOk());

    refused(
        chargeForService(cashier, order, Map.of("charged", false)),
        403,
        "SERVICE_CHARGE_NEEDS_MANAGER");
    String approval = approval(cashier, "SERVICE_CHARGE", Map.of("orderId", order));
    JsonNode off =
        json(
            chargeForService(cashier, order, Map.of("charged", false, "approvalId", approval))
                .expectStatus()
                .isOk());
    assertThat(off.at("/serviceCharge/origin").asString()).isEqualTo("REMOVED");
    assertThat(off.at("/totals/serviceCharge").asString()).isEqualTo("0.00");
    // What a manager decided stays, however many guests come.
    JsonNode nine = json(count(order, 9).expectStatus().isOk());
    assertThat(nine.at("/totals/serviceCharge").asString()).isEqualTo("0.00");
    JsonNode again =
        json(chargeForService(cashier, order, Map.of("charged", true)).expectStatus().isOk());
    assertThat(again.at("/serviceCharge/origin").asString()).isEqualTo("GUESTS");
  }

  @Test
  void smallGroup_isChargedWhenStaffSaySo_onWhatTheDishesComeTo() {
    String order = dinner();
    refused(
        chargeForService(cashier, order, Map.of("charged", true)), 422, "SERVICE_CHARGE_NOT_SET");
    chargeService(Map.of("percent", "10"));

    JsonNode charged =
        json(chargeForService(cashier, order, Map.of("charged", true)).expectStatus().isOk());
    assertThat(charged.at("/serviceCharge/origin").asString()).isEqualTo("STAFF");
    assertThat(charged.at("/totals/serviceCharge").asString()).isEqualTo("2.80");
    String soup = charged.at("/lines/0/lineId").asString();
    String steak = charged.at("/lines/1/lineId").asString();
    JsonNode more = json(change(order, keep(soup, 2), keep(steak, 1)).expectStatus().isOk());
    assertThat(more.at("/totals/serviceCharge").asString()).isEqualTo("3.60");
    JsonNode less =
        json(
            owner
                .send(
                    HttpMethod.PUT,
                    "/api/v1/orders/%s/staff-discount".formatted(order),
                    Map.of("percent", "50", "reason", "COMPLAINT"),
                    headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
                .expectStatus()
                .isOk());
    assertThat(less.at("/totals/serviceCharge").asString()).isEqualTo("1.80");

    JsonNode own =
        json(moveLines(cashier, order, "*", Map.of("lines", List.of(keep(soup, 1))))
                .expectStatus()
                .isOk())
            .get("to");
    assertThat(own.at("/totals/serviceCharge").asString()).isEqualTo("0.80");
    json(
        chargeForService(cashier, own.get("id").asString(), Map.of("charged", false))
            .expectStatus()
            .isOk());
  }

  @Test
  void twoSmallGroupsPutTogether_areLargeEnough_andTheChargeCanBeTaxed() {
    chargeService(Map.of("percent", "20", "fromGuests", 8, "taxed", true));
    String first = dinner();
    String second = dinner();
    JsonNode both =
        json(moveLines(cashier, second, "*", Map.of("toOrderId", first)).expectStatus().isOk())
            .get("to");
    assertThat(both.at("/totals/serviceCharge").asString()).isEqualTo("11.20");
    BigDecimal rate =
        new BigDecimal(
            read(cashier, "/api/v1/locations/%s".formatted(location)).get("taxRate").asString());
    assertThat(amount(both, "tax"))
        .isEqualByComparingTo(
            new BigDecimal("67.20").multiply(rate).setScale(2, RoundingMode.HALF_UP));
    Map<String, Object> alone = new HashMap<>(dish("Steak", mains, false));
    JsonNode placed =
        json(
            takeOrder(cashier, Map.of("tableId", tableSeven, "guests", 8, "lines", List.of(alone)))
                .expectStatus()
                .isCreated());
    assertThat(placed.at("/totals/serviceCharge").asString()).isEqualTo("4.00");
  }

  private void chargeService(Map<String, Object> charge) {
    JsonNode now = read(cashier, setupPath());
    Map<String, Object> setup = new HashMap<>();
    setup.put("tablesOn", true);
    setup.put("rooms", now.get("rooms"));
    setup.put("courses", now.get("courses"));
    setup.put("serviceCharge", charge);
    JsonNode changed = json(changeSetup(manager(), "*", setup).expectStatus().isOk());
    assertThat(new BigDecimal(changed.at("/serviceCharge/percent").asString()))
        .isEqualByComparingTo(charge.get("percent").toString());
  }

  private ResponseSpec count(String order, int guests) {
    return seat(cashier, order, "*", Map.of("tableId", tableSeven, "guests", guests));
  }

  private static ResponseSpec chargeForService(
      ApiSession by, String order, Map<String, Object> body) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/service-charge".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private static BigDecimal amount(JsonNode order, String part) {
    return new BigDecimal(order.at("/totals/" + part).asString());
  }

  private static ResponseSpec moveLines(
      ApiSession by, String order, String version, Map<String, Object> body) {
    return by.send(
        HttpMethod.POST,
        "/api/v1/orders/%s/moved-lines".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  /** Soup for seat 2 now, and a steak for seat 3 that waits, at table 7 with four guests. */
  private String dinner() {
    Map<String, Object> soup = new HashMap<>(dish("Soup", starters, false));
    soup.put("seat", 2);
    Map<String, Object> steak = new HashMap<>(dish("Steak", mains, true));
    steak.put("seat", 3);
    return json(takeOrder(
                cashier, Map.of("tableId", tableSeven, "guests", 4, "lines", List.of(soup, steak)))
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  private static Map<String, Object> dish(String name, String course, boolean held) {
    return Map.of(
        "customItem",
        Map.of("name", name, "price", name.equals("Soup") ? "8.00" : "20.00"),
        "quantity",
        1,
        "courseId",
        course,
        "held",
        held);
  }

  private static Map<String, Object> keep(String line, int quantity) {
    return Map.of("lineId", line, "quantity", quantity);
  }

  @SafeVarargs
  private ResponseSpec change(String order, Map<String, Object>... lines) {
    return changeTo(order, Map.of("fulfillment", "FOR_HERE", "lines", List.of(lines)));
  }

  private ResponseSpec changeTo(String order, Map<String, Object> body) {
    return cashier.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order?canAskWhy=true".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private static ResponseSpec seat(
      ApiSession by, String order, String version, Map<String, Object> body) {
    return by.send(
        HttpMethod.PUT,
        "/api/v1/orders/%s/table".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static ResponseSpec send(ApiSession by, String order, String course) {
    return by.post("/api/v1/orders/%s/course-sends".formatted(order), Map.of("courseId", course));
  }

  private String tickets() {
    return "/api/v1/locations/%s/kitchen-tickets".formatted(location);
  }

  private String tickets(String order, String act) {
    return "%s/%s/%s".formatted(tickets(), order, act);
  }

  private JsonNode ticket(String order) {
    return StreamSupport.stream(read(cashier, tickets()).spliterator(), false)
        .filter(ticket -> ticket.get("orderId").asString().equals(order))
        .findFirst()
        .orElseThrow();
  }

  /** Setups are changed in the admin, not at a till. */
  private ApiSession manager() {
    return owner;
  }

  private String setupPath() {
    return "/api/v1/locations/%s/dining-setup".formatted(location);
  }

  private ResponseSpec changeSetup(ApiSession by, String version, Map<String, Object> setup) {
    return by.send(
        HttpMethod.PUT, setupPath(), setup, headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static Map<String, Object> setup(
      boolean on, List<Map<String, Object>> rooms, List<Map<String, Object>> courses) {
    return Map.of("tablesOn", on, "rooms", rooms, "courses", courses);
  }

  @SafeVarargs
  private static Map<String, Object> room(String name, Map<String, Object>... tables) {
    return Map.of("name", name, "tables", List.of(tables));
  }

  private static Map<String, Object> table(String name, int seats) {
    return Map.of("name", name, "seats", seats);
  }

  private static Map<String, Object> course(String name) {
    return Map.of("name", name, "categoryIds", List.of());
  }

  private static List<Integer> sizeOf(JsonNode drawn) {
    return List.of(drawn.get("width").asInt(), drawn.get("height").asInt());
  }

  private static List<String> names(JsonNode rows, String field) {
    List<String> names = new ArrayList<>();
    rows.forEach(row -> names.add(row.get(field).asString()));
    return names;
  }
}

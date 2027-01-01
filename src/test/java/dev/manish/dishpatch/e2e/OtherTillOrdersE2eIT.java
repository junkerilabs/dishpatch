package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Our orders go into a till that is not ours once each, or wait for a person (KAN-439). */
class OtherTillOrdersE2eIT extends TillE2eTest {

  private UUID linkId;
  private ApiSession link;

  @BeforeEach
  void pairLink() {
    link = linkNamed("Old till link");
  }

  @Test
  void order_isOfferedUntilItIsIn_andAgainAfterItChanged() {
    String order = takeOrder(cashier);

    JsonNode offered = onlyOffered();
    assertThat(offered.get("order").get("id").asString()).isEqualTo(order);
    assertThat(offered.hasNonNull("state")).isFalse();
    assertThat(offered.get("checked").asBoolean()).isFalse();
    // Asked again before the program said anything, such as after it restarted.
    assertThat(onlyOffered().get("order").get("id").asString()).isEqualTo(order);

    report(order, "IN", "1057", null).expectStatus().isNoContent();
    assertThat(offered()).isEmpty();
    assertThat(needingPerson()).isEmpty();
    JsonNode ticket =
        json(cashier.get("/api/v1/locations/%s/kitchen-tickets".formatted(location))).get(0);
    assertThat(ticket.get("otherTillNumber").asString()).isEqualTo("1057");

    openDrawer(cashier, "50.00");
    payCash(cashier, order, "10.00").expectStatus().isCreated();
    JsonNode paid = onlyOffered();
    assertThat(paid.get("state").asString()).isEqualTo("IN");
    assertThat(paid.get("otherNumber").asString()).isEqualTo("1057");
    assertThat(paid.get("order").get("payment").asString()).isEqualTo("PAID");
    report(order, "IN", null, null).expectStatus().isNoContent();
    assertThat(offered()).isEmpty();
  }

  @Test
  void failedOrder_waitsWithItsReason_untilItIsSentAfterAll() {
    String order = takeOrder(cashier);
    report(order, "FAILED", null, "No dish there is called Cola").expectStatus().isNoContent();

    assertThat(offered()).isEmpty();
    JsonNode waiting = onlyNeedingPerson();
    assertThat(waiting.get("state").asString()).isEqualTo("FAILED");
    assertThat(waiting.get("reason").asString()).isEqualTo("No dish there is called Cola");
    assertThat(waiting.get("order").get("id").asString()).isEqualTo(order);
    assertThat(waiting.get("order").get("lines")).hasSize(1);

    answer(cashier, order, "SEND").expectStatus().isNoContent();
    answer(cashier, order, "SEND").expectStatus().isNoContent();
    assertThat(needingPerson()).isEmpty();
    assertThat(onlyOffered().get("checked").asBoolean()).isTrue();

    report(order, "FAILED", null, "Still none").expectStatus().isNoContent();
    assertThat(onlyNeedingPerson().get("reason").asString()).isEqualTo("Still none");
    answer(cashier, order, "SEND").expectStatus().isNoContent();
    report(order, "IN", "1058", null).expectStatus().isNoContent();
    assertThat(needingPerson()).isEmpty();
    assertThat(offered()).isEmpty();
    refused(answer(cashier, order, "RANG_IN"), 409, "STALE_VERSION");
  }

  @Test
  void orderRungInByHand_isNeverOfferedAgain_andSaysSoWhenItWentInAnyway() {
    String order = takeOrder(cashier);
    report(order, "HELD", null, "May be the same as DoorDash 4F2A").expectStatus().isNoContent();

    // Whoever is beside the other till answers in the program's own window.
    answer(link, order, "RANG_IN").expectStatus().isNoContent();

    assertThat(needingPerson()).isEmpty();
    assertThat(offered()).isEmpty();
    report(order, "FAILED", null, "Late answer").expectStatus().isNoContent();
    assertThat(needingPerson()).isEmpty();
    refused(answer(cashier, order, "SEND"), 409, "STALE_VERSION");

    report(order, "IN", "1059", null).expectStatus().isNoContent();
    JsonNode twice = onlyNeedingPerson();
    assertThat(twice.get("state").asString()).isEqualTo("FOLLOW_UP");
    assertThat(twice.get("otherNumber").asString()).isEqualTo("1059");
    assertThat(twice.get("reason").asString()).contains("void one of the two");
  }

  @Test
  void orderNobodyPutInWithinTheHour_waitsForSomebody_insteadOfGoingInByItself() {
    String order = takeOrder(cashier);
    linkPairedEarlier("3 hours");
    placedEarlier(order, "61 minutes");

    assertThat(offered()).isEmpty();
    JsonNode waiting = onlyNeedingPerson();
    assertThat(waiting.hasNonNull("state")).isFalse();
    assertThat(waiting.get("order").get("id").asString()).isEqualTo(order);

    answer(cashier, order, "SEND").expectStatus().isNoContent();
    assertThat(needingPerson()).isEmpty();
    assertThat(onlyOffered().get("order").get("id").asString()).isEqualTo(order);
  }

  /** What guests at a table order changes until they pay, and they sit for longer than an hour. */
  @Test
  void orderAtTable_isForItOnceTheGuestsPaid_howeverLongTheySat() {
    String table =
        json(owner
                .send(
                    HttpMethod.PUT,
                    "/api/v1/locations/%s/dining-setup".formatted(location),
                    Map.of(
                        "tablesOn",
                        true,
                        "rooms",
                        List.of(
                            Map.of(
                                "name",
                                "Dining room",
                                "tables",
                                List.of(Map.of("name", "7", "seats", 4)))),
                        "courses",
                        List.of()),
                    headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
                .expectStatus()
                .isOk())
            .at("/rooms/0/tables/0/id")
            .asString();
    String order =
        json(takeOrder(
                    cashier,
                    Map.of(
                        "tableId",
                        table,
                        "guests",
                        2,
                        "lines",
                        List.of(
                            Map.of(
                                "customItem",
                                Map.of("name", "Soup", "price", "9.00"),
                                "quantity",
                                1))))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    linkPairedEarlier("3 hours");
    placedEarlier(order, "90 minutes");
    assertThat(offered()).isEmpty();
    assertThat(needingPerson()).isEmpty();

    openDrawer(cashier, "50.00");
    payCash(cashier, order, "20.00").expectStatus().isCreated();

    assertThat(needingPerson()).isEmpty();
    assertThat(onlyOffered().get("order").get("id").asString()).isEqualTo(order);
    report(order, "IN", "1061", null).expectStatus().isNoContent();
    assertThat(offered()).isEmpty();
  }

  @Test
  void whatIsLeftToDoThere_isTakenOffByHand_andLaterChangesAreNewsAgain() {
    String order = takeOrder(cashier);
    report(order, "IN", "1060", null).expectStatus().isNoContent();
    openDrawer(cashier, "50.00");
    payCash(cashier, order, "10.00").expectStatus().isCreated();
    report(order, "FOLLOW_UP", null, "Paid here: close order 1060 there")
        .expectStatus()
        .isNoContent();

    JsonNode left = onlyNeedingPerson();
    assertThat(left.get("state").asString()).isEqualTo("FOLLOW_UP");
    assertThat(left.get("otherNumber").asString()).isEqualTo("1060");
    refused(answer(cashier, order, "SEND"), 409, "STALE_VERSION");
    answer(cashier, order, "RANG_IN").expectStatus().isNoContent();
    assertThat(needingPerson()).isEmpty();
    assertThat(offered()).isEmpty();

    move(cashier, order, Map.of("status", "PREPARING")).expectStatus().isOk();
    assertThat(onlyOffered().get("otherNumber").asString()).isEqualTo("1060");
  }

  @Test
  void ordersFromThatTill_orFromBeforeTheLink_orCancelledFirst_areNotForIt() {
    String before = takeOrder(cashier);
    placedEarlier(before, "2 hours");
    String cancelled = takeOrder(cashier);
    move(manager, cancelled, Map.of("status", "CANCELLED", "reason", "Changed their mind"))
        .expectStatus()
        .isOk();
    sendOutside("OTHER_TILL", "1061");
    sendOutside("DOORDASH", "4F2A");

    assertThat(offered()).isEmpty();
    assertThat(needingPerson()).isEmpty();
  }

  @Test
  void linkPairedAgain_goesOnWhereTheOneBeforeStopped() {
    String done = takeOrder(cashier);
    report(done, "IN", "1062", null).expectStatus().isNoContent();
    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, linkId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    final String between = takeOrder(cashier);
    assertThat(needingPerson()).isEmpty();
    link.get(path("")).expectStatus().isUnauthorized();

    link = linkNamed("New link");

    assertThat(onlyOffered().get("order").get("id").asString()).isEqualTo(between);
  }

  @Test
  void programThatCameAsUpdate_keepsItsPairingAsTill() {
    Till paired = pairTill("Coneeko KDS");
    unpairLink();
    ApiSession updated = signedIn(paired.credential());
    final String order = takeOrder(cashier);
    // As long as it says nothing, it is a till or the program from before, which has its own list.
    assertThat(read(updated, path("")).get("orders")).isEmpty();

    updated.post("/api/v1/device/check-ins", Map.of()).expectStatus().isNoContent();

    assertThat(read(updated, path("")).get("orders")).hasSize(1);
    put(updated, order, "IN", "1063", null).expectStatus().isNoContent();
    assertThat(read(updated, path("")).get("orders")).isEmpty();
  }

  /** The program gives it the same mark there as the email itself would. */
  @Test
  void orderReadFromEmail_comesWithItsIdThere_andWhereItGoes() {
    ApiSession reader = signedIn(pairTill("Order emails").credential());
    sendOutside(
        reader,
        "DOORDASH",
        "4F2A",
        Map.of("guestPhone", "(215) 555-0142", "guestAddress", "12 Main St, Austin, TX 78701"));

    JsonNode offered = onlyOffered();

    assertThat(offered.get("externalId").asString()).isEqualTo("4F2A");
    assertThat(offered.get("delivery").asBoolean()).isTrue();
    JsonNode order = offered.get("order");
    assertThat(order.get("guestAddress").asString()).isEqualTo("12 Main St, Austin, TX 78701");
    assertThat(order.get("customer").get("phone").asString()).isEqualTo("+12155550142");

    report(order.get("id").asString(), "IN", "1064", null).expectStatus().isNoContent();
    // A service's own driver brings it, and the service keeps the address to itself.
    sendOutside(reader, "GRUBHUB", "77", Map.of("delivery", true));
    assertThat(onlyOffered().get("delivery").asBoolean()).isTrue();
    assertThat(onlyOffered().get("order").has("guestAddress")).isFalse();
  }

  @Test
  void programThatIsToldNotToTakeOrders_getsNone_andLaterOnlyThoseSinceItDoes() {
    final String order = takeOrder(cashier);
    checkIn(Map.of("takesOrders", false));

    assertThat(offered()).isEmpty();
    linkPairedEarlier("3 hours");
    placedEarlier(order, "61 minutes");
    // Nobody is to ring in what the restaurant chose to keep out of that till.
    assertThat(needingPerson()).isEmpty();

    checkIn(Map.of("takesOrders", true, "ordersSince", Instant.now().toString()));

    assertThat(offered()).isEmpty();
    assertThat(needingPerson()).isEmpty();
    String later = takeOrder(cashier);
    assertThat(onlyOffered().get("order").get("id").asString()).isEqualTo(later);
  }

  @Test
  void strangers_areRefused() {
    final String order = takeOrder(cashier);
    UUID elsewhere = saveLocation("elsewhere");

    refused(
        link.get("/api/v1/locations/%s/other-till-orders".formatted(elsewhere)),
        403,
        "ACCESS_DENIED");
    cashier.get(path("")).expectStatus().isForbidden();
    refused(put(link, UUID.randomUUID().toString(), "IN", "1", null), 404, "ORDER_NOT_FOUND");
    refused(answer(cashier, UUID.randomUUID().toString(), "SEND"), 404, "ORDER_NOT_FOUND");
    assertThat(onlyOffered().get("order").get("id").asString()).isEqualTo(order);
  }

  private ApiSession linkNamed(String name) {
    JsonNode answer =
        json(
            owner
                .post(
                    "/api/v1/admin/locations/%s/devices".formatted(location),
                    Map.of("name", name, "kind", "TILL_LINK"))
                .expectStatus()
                .isCreated());
    linkId = UUID.fromString(answer.get("device").get("id").asString());
    return signedIn(answer.get("credential").asString());
  }

  private void unpairLink() {
    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, linkId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    schemaOwner
        .jdbc()
        .sql(
            "UPDATE devices SET unpaired_at = now() - INTERVAL '2 days', created_at ="
                + " now() - INTERVAL '3 days' WHERE id = :id")
        .param("id", linkId)
        .update();
  }

  private ApiSession signedIn(String credential) {
    ApiSession session = browser(tenant);
    session.post("/api/v1/auth/device", Map.of("credential", credential)).expectStatus().isOk();
    return session;
  }

  private String path(String rest) {
    return "/api/v1/locations/%s/other-till-orders%s".formatted(location, rest);
  }

  private List<JsonNode> offered() {
    return read(link, path("")).get("orders").valueStream().toList();
  }

  private JsonNode onlyOffered() {
    List<JsonNode> orders = offered();
    assertThat(orders).hasSize(1);
    return orders.getFirst();
  }

  private List<JsonNode> needingPerson() {
    return read(cashier, path("/needing-person")).get("orders").valueStream().toList();
  }

  private JsonNode onlyNeedingPerson() {
    List<JsonNode> orders = needingPerson();
    assertThat(orders).hasSize(1);
    return orders.getFirst();
  }

  private ResponseSpec report(String order, String state, String number, String reason) {
    return put(link, order, state, number, reason);
  }

  /** Reports the order as it is now. */
  private ResponseSpec put(
      ApiSession program, String order, String state, String number, String reason) {
    Map<String, Object> body = new HashMap<>();
    body.put("state", state);
    body.put("otherNumber", number);
    body.put("reason", reason);
    body.put(
        "orderVersion",
        schemaOwner
            .jdbc()
            .sql("SELECT coalesce((SELECT version FROM orders WHERE id = CAST(:id AS uuid)), 0)")
            .param("id", order)
            .query(Long.class)
            .single());
    return program.send(HttpMethod.PUT, path("/" + order), body, headers -> {});
  }

  private ResponseSpec answer(ApiSession by, String order, String answer) {
    return by.post(path("/%s/answer".formatted(order)), Map.of("answer", answer));
  }

  private void placedEarlier(String order, String by) {
    schemaOwner
        .jdbc()
        .sql(
            "UPDATE orders SET placed_at = placed_at - CAST(:by AS interval)"
                + " WHERE id = CAST(:id AS uuid)")
        .param("by", by)
        .param("id", order)
        .update();
  }

  private void linkPairedEarlier(String by) {
    schemaOwner
        .jdbc()
        .sql("UPDATE devices SET created_at = created_at - CAST(:by AS interval) WHERE id = :id")
        .param("by", by)
        .param("id", linkId)
        .update();
  }

  private void checkIn(Map<String, Object> said) {
    link.post("/api/v1/device/check-ins", said).expectStatus().isNoContent();
  }

  private void sendOutside(String channel, String id) {
    sendOutside(link, channel, id, Map.of());
  }

  private void sendOutside(
      ApiSession program, String channel, String id, Map<String, Object> more) {
    Map<String, Object> order = new HashMap<>(more);
    order.put("number", id);
    order.put("revision", 1);
    order.put("placedAt", Instant.now().toString());
    order.put("paid", true);
    order.put("cancelled", false);
    order.put("fulfillment", "PICKUP");
    order.put("guestName", "Dana");
    order.put("specialInstructions", "");
    order.put(
        "lines", List.of(Map.of("name", "Momo", "quantity", 1, "unitPrice", "12.00", "note", "")));
    order.put("discount", "0.00");
    order.put("tax", "0.96");
    order.put("tip", "0.00");
    order.put("total", "12.96");
    program
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/external-orders/%s/%s".formatted(location, channel, id),
            order,
            headers -> {})
        .expectStatus()
        .isCreated();
  }
}

package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Paired programs send the orders a restaurant gets elsewhere, and the kitchen makes them. */
class ExternalOrdersE2eIT extends ApiE2eTest {

  private static final Instant PLACED = Instant.now().truncatedTo(ChronoUnit.SECONDS);

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private TransactionTemplate transactions;
  @Autowired private SchemaOwner schemaOwner;

  private Tenant tenant;
  private UUID location;
  private UUID momo;
  private ApiSession manager;
  private ApiSession tillLink;

  @BeforeEach
  void openKitchen() {
    tenant = newTenant();
    location =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(
                    status -> locations.save(CheckoutE2eIT.openLocation("main-street")).getId()));
    momo =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> {
                  UUID mains = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
                  return items
                      .save(
                          MenuItem.brandWide(mains, "Chicken Momo", "", new BigDecimal("12.00"), 0))
                      .getId();
                }));
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), managerId, location);
    manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    manager
        .send(
            HttpMethod.PUT,
            path("kitchen-setup"),
            Map.of(
                "lateYellowMinutes",
                8,
                "lateRedMinutes",
                15,
                "stations",
                List.of(station("Steamer", List.of(momo)), station("Wok", List.of()))),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk();
    tillLink = program("TILL_LINK");
  }

  @Test
  void newOrder_goesToTheKitchenAtOnce_withItsPricesNumberAndStations() {
    JsonNode sent =
        json(send(tillLink, "DOORDASH", "dd-1", order(1, "31.48")).expectStatus().isCreated());

    assertThat(sent.get("status").asString()).isEqualTo("CONFIRMED");
    JsonNode ticket = onlyTicket();
    assertThat(id(ticket, "orderId")).isEqualTo(id(sent, "orderId"));
    assertThat(ticket.get("channel").asString()).isEqualTo("DOORDASH");
    assertThat(ticket.get("externalNumber").asString()).isEqualTo("4F2A");
    assertThat(ticket.get("customerName").asString()).isEqualTo("Dana");
    // The dish of the menu goes to its station, whatever case it is written in; the other goes to
    // the station that was named, and one that nobody knows to expo alone.
    assertThat(stationNames(ticket)).containsExactly("Steamer", "Wok");
    JsonNode order = read(sent);
    assertThat(order.get("externalNumber").asString()).isEqualTo("4F2A");
    assertThat(id(order.get("lines").get(0), "itemId")).isEqualTo(momo);
    assertThat(order.get("lines").get(0).get("unitPrice").asString()).isEqualTo("13.50");
    assertThat(order.get("lines").get(0).get("specialInstructions").asString())
        .isEqualTo("Extra spicy");
    assertThat(order.get("totals").get("subtotal").asString()).isEqualTo("27.00");
    assertThat(order.get("totals").get("tax").asString()).isEqualTo("2.16");
    assertThat(order.get("totals").get("restaurantFee").asString()).isEqualTo("2.32");
    assertThat(order.get("totals").get("total").asString()).isEqualTo("31.48");
    assertThat(order.get("payment").asString()).isEqualTo("PAID");
    assertThat(order.get("paymentMethod").asString()).isEqualTo("ELSEWHERE");
  }

  @Test
  void sameOrderSentAgain_byEitherProgram_isOneOrder() {
    JsonNode first =
        json(send(tillLink, "GRUBHUB", "gh-1", order(1, "31.48")).expectStatus().isCreated());
    JsonNode again =
        json(send(tillLink, "GRUBHUB", "gh-1", order(1, "31.48")).expectStatus().isOk());
    JsonNode fromReader =
        json(
            send(program("ORDER_READER"), "GRUBHUB", "gh-1", order(2, "31.48"))
                .expectStatus()
                .isOk());

    assertThat(again).isEqualTo(first);
    assertThat(fromReader).isEqualTo(first);
    assertThat(tickets()).hasSize(1);
    assertThat(onlyTicket().hasNonNull("changedAt")).isFalse();
  }

  @Test
  void orderSentManyTimesAtOnce_isPlacedOnce() {
    ApiSession reader = program("ORDER_READER");
    List<Future<Integer>> answers;
    try (ExecutorService programs = Executors.newVirtualThreadPerTaskExecutor()) {
      answers =
          IntStream.range(0, 8)
              .mapToObj(i ->
                  programs.submit(() ->
                      send(i % 2 == 0 ? tillLink : reader, "DOORDASH", "dd-1", order(1, "31.48"))
                          .returnResult()
                          .getStatus()
                          .value()))
              .toList();
    }

    assertThat(answers).extracting(Future::resultNow).containsOnly(200, 201);
    assertThat(answers).extracting(Future::resultNow).containsOnlyOnce(201);
    assertThat(tickets()).hasSize(1);
  }

  @Test
  void changedOrder_showsTheKitchenWhatIsNew_andTakesOverTheMoney() {
    Map<String, Object> first = order(1, "31.48");
    first.put("paid", false);
    JsonNode sent = json(send(tillLink, "OTHER_TILL", "88", first).expectStatus().isCreated());
    assertThat(read(sent).get("payment").asString()).isEqualTo("CASH_DUE");
    Map<String, Object> second = order(2, "40.00");
    second.put(
        "lines",
        List.of(
            line("CHICKEN  momo", 1, "13.50", "Extra spicy", null),
            line("Naan", 2, "4.00", "", "wok")));

    json(send(tillLink, "OTHER_TILL", "88", second).expectStatus().isOk());

    JsonNode ticket = onlyTicket();
    assertThat(ticket.get("lines")).hasSize(2);
    assertThat(ticket.get("lines").get(0).hasNonNull("change")).isFalse();
    assertThat(ticket.get("lines").get(1).get("itemName").asString()).isEqualTo("Naan");
    assertThat(ticket.get("lines").get(1).get("change").asString()).isEqualTo("ADDED");
    assertThat(ticket.get("removedLines")).hasSize(2);
    JsonNode order = read(sent);
    assertThat(order.get("totals").get("subtotal").asString()).isEqualTo("21.50");
    assertThat(order.get("totals").get("total").asString()).isEqualTo("40.00");
    assertThat(order.get("payment").asString()).isEqualTo("PAID");
  }

  @Test
  void anotherQuantity_changesTheLine_andKeepsWhatTheKitchenFinished() {
    JsonNode sent =
        json(send(tillLink, "OTHER_TILL", "88", order(1, "31.48")).expectStatus().isCreated());
    UUID naan = id(onlyTicket().get("lines").get(1), "lineId");
    manager
        .send(
            HttpMethod.PUT,
            path("kitchen-tickets/%s/lines/%s/done".formatted(id(sent, "orderId"), naan)),
            Map.of("done", true),
            headers -> {})
        .expectStatus()
        .isOk();
    Map<String, Object> more = order(2, "44.98");
    List<Map<String, Object>> lines = lines();
    lines.getFirst().put("quantity", 2);
    more.put("lines", lines);

    send(tillLink, "OTHER_TILL", "88", more).expectStatus().isOk();

    JsonNode now = onlyTicket().get("lines");
    assertThat(now.get(0).get("change").asString()).isEqualTo("CHANGED");
    assertThat(now.get(0).get("quantityBefore").asInt()).isEqualTo(1);
    assertThat(now.get(0).get("done").asBoolean()).isFalse();
    assertThat(now.get(1).get("done").asBoolean()).isTrue();
  }

  @Test
  void numberInTheTillBeside_isOnTheTicket_andStaysWhenLeftOut() {
    Map<String, Object> order = order(1, "31.48");
    order.put("tillNumber", "1042");
    send(tillLink, "DOORDASH", "dd-1", order).expectStatus().isCreated();
    assertThat(onlyTicket().get("otherTillNumber").asString()).isEqualTo("1042");

    send(tillLink, "DOORDASH", "dd-1", order(2, "31.48")).expectStatus().isOk();
    assertThat(onlyTicket().get("otherTillNumber").asString()).isEqualTo("1042");
  }

  @Test
  void onlyPaidLater_isNoNewsForTheKitchen() {
    Map<String, Object> unpaid = order(1, "31.48");
    unpaid.put("paid", false);
    JsonNode sent = json(send(tillLink, "OTHER_TILL", "88", unpaid).expectStatus().isCreated());

    send(tillLink, "OTHER_TILL", "88", order(2, "31.48")).expectStatus().isOk();

    assertThat(read(sent).get("payment").asString()).isEqualTo("PAID");
    assertThat(onlyTicket().hasNonNull("changedAt")).isFalse();
  }

  /** The program learns the number an order got on the old till only after it sent it. */
  @Test
  void onlyAnotherLabelOrName_isNoNewsForTheKitchen() {
    send(tillLink, "GRUBHUB", "GH-1", order(1, "31.48")).expectStatus().isCreated();
    Map<String, Object> labelled = order(2, "31.48");
    labelled.put("label", "Old till 108948");
    labelled.put("guestName", "Dana R.");

    send(tillLink, "GRUBHUB", "GH-1", labelled).expectStatus().isOk();

    JsonNode ticket = onlyTicket();
    assertThat(ticket.get("label").asString()).isEqualTo("Old till 108948");
    assertThat(ticket.get("customerName").asString()).isEqualTo("Dana R.");
    assertThat(ticket.hasNonNull("changedAt")).isFalse();
  }

  /** A till that is not ours may count from the start again, as after it was set up anew. */
  @Test
  void phoneAndAddress_areStaffsToRead_andFollowTheOrder() {
    Map<String, Object> first = order(1, "31.48");
    first.put("guestPhone", "+15125550142");
    first.put("guestAddress", " 12 Main St, Apt 3, Austin, TX 78701 ");
    JsonNode sent = json(send(tillLink, "DOORDASH", "dd-1", first).expectStatus().isCreated());

    JsonNode order = read(sent);
    assertThat(order.get("customer").get("phone").asString()).isEqualTo("+15125550142");
    assertThat(order.get("guestAddress").asString())
        .isEqualTo("12 Main St, Apt 3, Austin, TX 78701");
    // The service's own driver collects it, so it is no delivery of the restaurant's.
    assertThat(order.get("fulfillment").asString()).isEqualTo("PICKUP");
    assertThat(order.has("deliveryAddress")).isFalse();

    Map<String, Object> moved = order(2, "31.48");
    moved.put("guestAddress", "1 Elm St, Austin, TX 78701");
    send(tillLink, "DOORDASH", "dd-1", moved).expectStatus().isOk();
    order = read(sent);
    assertThat(order.get("guestAddress").asString()).isEqualTo("1 Elm St, Austin, TX 78701");
    assertThat(order.get("customer").has("phone")).isFalse();
    assertThat(order.has("changedAt")).isFalse();

    send(tillLink, "DOORDASH", "dd-1", order(3, "31.48")).expectStatus().isOk();
    assertThat(read(sent).has("guestAddress")).isFalse();
    moved.put("guestPhone", "555-0142");
    JsonNode kept = json(send(tillLink, "DOORDASH", "dd-2", moved).expectStatus().isCreated());
    assertThat(read(kept).get("customer").has("phone")).isFalse();
  }

  /**
   * Coneeko KDS 1.8.3 shortens {@code Cal [DoorDash]} to {@code Cal [.}, and is out in restaurants.
   */
  @Test
  void guestName_isReadable_whateverThatTillKeepsThere() {
    Map<String, Object> cut = order(1, "31.48");
    cut.put("guestName", "Cal [.");
    Map<String, Object> tagged = order(1, "31.48");
    tagged.put("guestName", "SMITH, LEILA [Pick up]");
    tagged.put("guestPhone", "(215) 555-0142");
    tagged.put("specialInstructions", "No cutlery");
    Map<String, Object> nobody = order(1, "31.48");
    nobody.put("guestName", "[.");

    JsonNode first =
        read(json(send(tillLink, "OTHER_TILL", "901", cut).expectStatus().isCreated()));
    JsonNode second =
        read(json(send(tillLink, "OTHER_TILL", "902", tagged).expectStatus().isCreated()));
    JsonNode third =
        read(json(send(tillLink, "OTHER_TILL", "903", nobody).expectStatus().isCreated()));

    assertThat(first.get("guest").get("name").asString()).isEqualTo("Cal");
    assertThat(second.get("guest").get("name").asString()).isEqualTo("Leila Smith");
    assertThat(second.get("customer").get("phone").asString()).isEqualTo("+12155550142");
    assertThat(second.get("specialInstructions").asString())
        .isEqualTo("No cutlery\nBeside the name: Pick up");
    assertThat(third.get("guest").get("name").asString()).isEqualTo("Guest");
    assertThat(asSent("902")).isEqualTo("SMITH, LEILA [Pick up] | (215) 555-0142");

    // Sent again after a change there: the same guest, and no news for the kitchen in the name.
    cut.put("revision", 2);
    send(tillLink, "OTHER_TILL", "901", cut).expectStatus().isOk();
    JsonNode again = read(json(send(tillLink, "OTHER_TILL", "901", cut).expectStatus().isOk()));
    assertThat(again.get("guest").get("name").asString()).isEqualTo("Cal");
    assertThat(again.has("changedAt")).isFalse();
  }

  private String asSent(String externalId) {
    return schemaOwner
        .jdbc()
        .sql("SELECT external_guest FROM orders WHERE external_id = :id")
        .param("id", externalId)
        .query(String.class)
        .single();
  }

  @Test
  void idOfAnOrderOfAnotherDay_changesNothing_andIsRefused() {
    Map<String, Object> old = order(1, "31.48");
    old.put("placedAt", PLACED.minus(2, ChronoUnit.DAYS));
    JsonNode sent = json(send(tillLink, "OTHER_TILL", "88", old).expectStatus().isCreated());

    for (Map<String, Object> other : List.of(order(9, "99.00"), cancelled(10))) {
      send(tillLink, "OTHER_TILL", "88", other)
          .expectStatus()
          .isEqualTo(409)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("EXTERNAL_ID_REUSED");
    }

    assertThat(read(sent).get("totals").get("total").asString()).isEqualTo("31.48");
    assertThat(read(sent).get("status").asString()).isEqualTo("CONFIRMED");
    send(tillLink, "OTHER_TILL", "88-2", order(1, "31.48")).expectStatus().isCreated();
  }

  /** Beside an old till there may be one pairing for both directions, and that one is a till. */
  @Test
  void pairedTill_sendsOrdersFromOutside_atItsOwnLocation_untilItIsUnpaired() {
    final UUID elsewhere =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(
                    status -> locations.save(CheckoutE2eIT.openLocation("harbor")).getId()));
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    ApiSession till = program("TILL");
    assertThat(json(till.get("/api/v1/device")).get("features").toString())
        .contains("EXTERNAL_ORDERS");

    for (String channel : List.of("DOORDASH", "GRUBHUB", "OTHER_WEBSITE", "OTHER_TILL")) {
      send(till, channel, "1", order(1, "31.48")).expectStatus().isCreated();
    }
    send(tillLink, "OTHER_TILL", "1", order(1, "31.48")).expectStatus().isOk();
    assertThat(tickets()).hasSize(4);
    till.send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/external-orders/DOORDASH/2".formatted(elsewhere),
            order(1, "31.48"),
            headers -> {})
        .expectStatus()
        .isForbidden();

    UUID device = id(json(till.get("/api/v1/device")), "id");
    manager
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, device),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    send(till, "DOORDASH", "3", order(1, "31.48")).expectStatus().isUnauthorized();
  }

  @Test
  void olderRevision_changesNothing() {
    JsonNode sent =
        json(send(tillLink, "OTHER_TILL", "88", order(5, "31.48")).expectStatus().isCreated());

    send(tillLink, "OTHER_TILL", "88", order(4, "99.00")).expectStatus().isOk();

    assertThat(read(sent).get("totals").get("total").asString()).isEqualTo("31.48");
  }

  @Test
  void cancelledOrder_isCancelledHere_andStaysSo() {
    JsonNode sent =
        json(send(tillLink, "OTHER_TILL", "88", order(1, "31.48")).expectStatus().isCreated());

    JsonNode cancelled =
        json(send(tillLink, "OTHER_TILL", "88", cancelled(2)).expectStatus().isOk());
    JsonNode reopened =
        json(send(tillLink, "OTHER_TILL", "88", order(3, "31.48")).expectStatus().isOk());

    assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(reopened.get("status").asString()).isEqualTo("CANCELLED");
    assertThat(read(sent).get("history").get(2).get("reason").asString())
        .isEqualTo("Cancelled elsewhere");
  }

  @Test
  void orderCancelledBeforeItCame_leavesNoCopy() {
    send(tillLink, "OTHER_TILL", "88", cancelled(1)).expectStatus().isNoContent();

    assertThat(tickets()).isEmpty();
  }

  @Test
  void cancelledAfterItWasHandedOver_staysHandedOver() {
    JsonNode sent =
        json(send(tillLink, "OTHER_TILL", "88", order(1, "31.48")).expectStatus().isCreated());
    for (String status : List.of("READY_FOR_PICKUP", "PICKED_UP")) {
      manager
          .send(
              HttpMethod.PATCH,
              "/api/v1/orders/%s/status".formatted(id(sent, "orderId")),
              Map.of("status", status),
              headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
          .expectStatus()
          .isOk();
    }

    JsonNode after = json(send(tillLink, "OTHER_TILL", "88", cancelled(2)).expectStatus().isOk());

    assertThat(after.get("status").asString()).isEqualTo("PICKED_UP");
  }

  @Test
  void orderForLater_waitsForItsKitchenTime_andOneForThePastIsForNow() {
    Map<String, Object> later = order(1, "31.48");
    later.put("requestedTime", PLACED.plus(5, ChronoUnit.HOURS));
    send(tillLink, "OTHER_WEBSITE", "w-1", later).expectStatus().isCreated();
    assertThat(tickets()).isEmpty();
    assertThat(json(manager.get(path("kitchen-tickets?later=true")))).hasSize(1);

    Map<String, Object> past = order(1, "31.48");
    past.put("requestedTime", PLACED.minus(5, ChronoUnit.MINUTES));
    send(tillLink, "OTHER_WEBSITE", "w-2", past).expectStatus().isCreated();
    assertThat(onlyTicket().hasNonNull("requestedTime")).isFalse();
  }

  @Test
  void orderPromisedWithinTheHour_isInTheKitchenAtOnce_withItsTime() {
    Map<String, Object> soon = order(1, "31.48");
    Instant promised = PLACED.plus(55, ChronoUnit.MINUTES);
    soon.put("requestedTime", promised);

    send(tillLink, "DOORDASH", "dd-1", soon).expectStatus().isCreated();

    assertThat(Instant.parse(onlyTicket().get("requestedTime").asString())).isEqualTo(promised);
  }

  /** The place that took the money gives it back; a till here takes none for it either. */
  @Test
  void moneyOfTheOrder_isNeverTakenOrGivenBackHere() {
    Map<String, Object> unpaid = order(1, "31.48");
    unpaid.put("paid", false);
    for (Map<String, Object> order : List.of(order(1, "31.48"), unpaid)) {
      UUID id =
          id(json(send(tillLink, "DOORDASH", UUID.randomUUID().toString(), order)), "orderId");
      manager
          .send(
              HttpMethod.POST,
              "/api/v1/orders/%s/refunds".formatted(id),
              Map.of("kind", "FULL", "reason", "Cold food"),
              headers -> headers.set("Idempotency-Key", UUID.randomUUID().toString()))
          .expectStatus()
          .isEqualTo(422)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("REFUND_NOT_REFUNDABLE");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"WEBSITE", "TILL", "APP"})
  void ownChannels_areNotSentFromOutside(String channel) {
    refused(send(tillLink, channel, "1", order(1, "31.48")));
  }

  @Test
  void readerOfEmails_bringsNewOrdersOnlyFromPlacesThatAreLive() {
    ApiSession reader = paired("ORDER_READER");
    JsonNode off = json(reader.get(path("email-order-sources")).expectStatus().isOk());
    assertThat(off.get("doordash").get("mode").asString()).isEqualTo("OFF");
    notLive(send(reader, "DOORDASH", "dd-1", order(1, "31.48")));

    emails("LIST_ONLY", "OFF", "LIVE").expectStatus().isOk();

    JsonNode chosen = json(reader.get(path("email-order-sources")).expectStatus().isOk());
    assertThat(chosen.get("website").get("mode").asString()).isEqualTo("LIST_ONLY");
    assertThat(Instant.parse(chosen.get("doordash").get("since").asString()))
        .isAfter(Instant.now().minusSeconds(60));
    assertThat(chosen.get("grubhub").hasNonNull("since")).isFalse();
    send(reader, "DOORDASH", "dd-1", order(1, "31.48")).expectStatus().isCreated();
    notLive(send(reader, "OTHER_WEBSITE", "web-1", order(1, "31.48")));
    notLive(send(reader, "GRUBHUB", "gh-1", order(1, "31.48")));
    // The program beside the other till has settings of its own.
    send(tillLink, "GRUBHUB", "gh-1", order(1, "31.48")).expectStatus().isCreated();

    emails("LIST_ONLY", "OFF", "LIST_ONLY").expectStatus().isOk();

    notLive(send(reader, "DOORDASH", "dd-2", order(1, "31.48")));
    // What is here already still changes, such as when its guest cancels.
    assertThat(
            json(send(reader, "DOORDASH", "dd-1", cancelled(2)).expectStatus().isOk())
                .get("status")
                .asString())
        .isEqualTo("CANCELLED");
  }

  @Test
  void changingWhichEmailsBringOrders_takesTheVersionThatWasRead_andIsAudited() {
    emails("LIVE", "OFF", "OFF").expectStatus().isOk();
    manager
        .send(
            HttpMethod.PUT,
            path("email-order-sources"),
            Map.of("website", "OFF", "grubhub", "OFF", "doordash", "OFF"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isEqualTo(412);
    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    """
                    SELECT detail FROM audit_events
                     WHERE tenant_id = :tenantId AND action = 'EMAIL_ORDER_SOURCES_CHANGED'
                    """)
                .param("tenantId", tenant.getId())
                .query(String.class)
                .list())
        .containsExactly("OTHER_WEBSITE OFF to LIVE");
  }

  @Test
  void readerOfEmails_learnsWhichOrdersDoNotMatchItsEmails() {
    ApiSession reader = paired("ORDER_READER");
    for (String id : List.of("dd-1", "dd-2", "dd-2-again", "dd-4")) {
      send(tillLink, "DOORDASH", id, order(1, "31.48")).expectStatus().isCreated();
    }
    // Nobody read the emails of this place, so it says nothing about it.
    send(tillLink, "GRUBHUB", "gh-1", order(1, "31.48")).expectStatus().isCreated();
    Instant now = Instant.now();

    JsonNode found =
        json(
            reader
                .send(
                    HttpMethod.POST,
                    path("email-order-comparisons"),
                    Map.of(
                        "from",
                        now.minusSeconds(86_400),
                        "to",
                        now.plusSeconds(3_600),
                        "channels",
                        List.of("DOORDASH"),
                        "orders",
                        List.of(
                            emailed("dd-1", now, "31.48"),
                            emailed("dd-2", now, "31.48"),
                            emailed("dd-3", now, "12.00"),
                            emailed("dd-4", now, "30.00"),
                            emailed("dd-old", now.minusSeconds(100_000), "9.00"))),
                    headers -> {})
                .expectStatus()
                .isOk());

    assertThat(found.get("read").asInt()).isEqualTo(4);
    assertThat(ids(found.get("missing"))).containsExactly("dd-3");
    assertThat(ids(found.get("extra"))).containsExactly("dd-2-again");
    assertThat(ids(found.get("different"))).containsExactly("dd-4");
    assertThat(found.get("different").get(0).get("total").asString()).isEqualTo("31.48");
  }

  @Test
  void comparison_isOfAtMostTwoDays_andOnlyOfPlacesThatSendEmails() {
    ApiSession reader = paired("ORDER_READER");
    Instant now = Instant.now();
    for (Map<String, Object> wrong :
        List.<Map<String, Object>>of(
            Map.of("from", now.minusSeconds(300_000), "channels", List.of("DOORDASH")),
            Map.of("from", now.plusSeconds(1), "channels", List.of("DOORDASH")),
            Map.of("from", now.minusSeconds(60), "channels", List.of("TILL")))) {
      Map<String, Object> body = new HashMap<>(wrong);
      body.put("to", now);
      body.put("orders", List.of());
      refused(reader.send(HttpMethod.POST, path("email-order-comparisons"), body, headers -> {}));
    }
  }

  private static Map<String, Object> emailed(String id, Instant placedAt, String total) {
    return Map.of(
        "channel",
        "DOORDASH",
        "externalId",
        id,
        "number",
        id,
        "placedAt",
        placedAt,
        "dishes",
        3,
        "total",
        total);
  }

  private static List<String> ids(JsonNode orders) {
    return orders.valueStream().map(order -> order.get("externalId").asString()).toList();
  }

  @Test
  void readerOfEmails_sendsNoOrdersOfTheTill_andNoProgramReadsOrders() {
    ApiSession reader = program("ORDER_READER");

    refused(send(reader, "OTHER_TILL", "88", order(1, "31.48")));
    send(reader, "OTHER_WEBSITE", "88", order(1, "31.48")).expectStatus().isCreated();
    for (ApiSession program : List.of(reader, tillLink)) {
      program.get(path("kitchen-tickets")).expectStatus().isForbidden();
      program.get("/api/v1/orders").expectStatus().isForbidden();
      program.get("/api/v1/device").expectStatus().isOk();
    }
  }

  @Test
  void deliveryOrNoLines_isRefused() {
    Map<String, Object> delivery = order(1, "31.48");
    delivery.put("fulfillment", "DELIVERY");
    refused(send(tillLink, "DOORDASH", "dd-1", delivery));
    Map<String, Object> empty = order(1, "31.48");
    empty.put("lines", List.of());
    refused(send(tillLink, "DOORDASH", "dd-1", empty));
  }

  private static Map<String, Object> station(String name, List<UUID> dishes) {
    return Map.of("name", name, "color", "#1f8a4c", "categoryIds", List.of(), "itemIds", dishes);
  }

  /** A paired program; one that reads emails may send the orders of every place. */
  private ApiSession program(String kind) {
    if ("ORDER_READER".equals(kind)) {
      emails("LIVE", "LIVE", "LIVE").expectStatus().isOk();
    }
    return paired(kind);
  }

  private ResponseSpec emails(String website, String grubhub, String doordash) {
    String version =
        manager
            .get(path("email-order-sources"))
            .expectStatus()
            .isOk()
            .returnResult(String.class)
            .getResponseHeaders()
            .getETag();
    return manager.send(
        HttpMethod.PUT,
        path("email-order-sources"),
        Map.of("website", website, "grubhub", grubhub, "doordash", doordash),
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static void notLive(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("EMAIL_SOURCE_NOT_LIVE");
  }

  private ApiSession paired(String kind) {
    JsonNode paired =
        json(
            manager
                .post(
                    "/api/v1/admin/locations/%s/devices".formatted(location),
                    Map.of("name", kind, "kind", kind))
                .expectStatus()
                .isCreated());
    ApiSession program = browser(tenant);
    program
        .post("/api/v1/auth/device", Map.of("credential", paired.get("credential").asString()))
        .expectStatus()
        .isOk();
    return program;
  }

  private ResponseSpec send(
      ApiSession program, String channel, String externalId, Map<String, Object> order) {
    return program.send(
        HttpMethod.PUT,
        path("external-orders/%s/%s".formatted(channel, externalId)),
        order,
        headers -> {});
  }

  private static Map<String, Object> order(int revision, String total) {
    Map<String, Object> order = new HashMap<>();
    order.put("revision", revision);
    order.put("number", "4F2A");
    order.put("placedAt", PLACED);
    order.put("paid", true);
    order.put("fulfillment", "PICKUP");
    order.put("guestName", "Dana");
    order.put("tax", "2.16");
    order.put("total", total);
    order.put("lines", lines());
    return order;
  }

  private static Map<String, Object> cancelled(int revision) {
    Map<String, Object> order = order(revision, "31.48");
    order.put("cancelled", true);
    return order;
  }

  private static List<Map<String, Object>> lines() {
    return List.of(
        line("CHICKEN  momo", 1, "13.50", "Extra spicy", null),
        line("Garlic naan", 1, "4.50", "", "wok"),
        line("Something new", 1, "9.00", "", "Bakery"));
  }

  private static Map<String, Object> line(
      String name, int quantity, String unitPrice, String note, String station) {
    Map<String, Object> line = new HashMap<>();
    line.put("name", name);
    line.put("quantity", quantity);
    line.put("unitPrice", unitPrice);
    line.put("note", note);
    line.put("station", station);
    return line;
  }

  private JsonNode read(JsonNode sent) {
    return json(manager.get("/api/v1/orders/" + id(sent, "orderId")).expectStatus().isOk());
  }

  private JsonNode tickets() {
    return json(manager.get(path("kitchen-tickets")).expectStatus().isOk());
  }

  private JsonNode onlyTicket() {
    JsonNode tickets = tickets();
    assertThat(tickets).hasSize(1);
    return tickets.get(0);
  }

  private static List<String> stationNames(JsonNode ticket) {
    return ticket.get("stations").valueStream().map(row -> row.get("name").asString()).toList();
  }

  private static void refused(ResponseSpec response) {
    response
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
  }

  private String path(String rest) {
    return "/api/v1/locations/%s/%s".formatted(location, rest);
  }

  private static UUID id(JsonNode row, String name) {
    return UUID.fromString(row.get(name).asString());
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

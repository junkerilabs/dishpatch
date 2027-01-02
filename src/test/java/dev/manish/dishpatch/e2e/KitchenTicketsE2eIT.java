package dev.manish.dishpatch.e2e;

import static java.time.temporal.ChronoUnit.MINUTES;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.application.OrderPlacement;
import dev.manish.dishpatch.order.domain.DeliveryAddress;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.ScenarioColumns;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Cooks and expo work through tickets: lines done, start, bump, recall and cancel (KAN-370). */
class KitchenTicketsE2eIT extends ApiE2eTest {

  private static final String SCENARIOS = "/scenarios/kitchen/tickets.csv";
  private static final String EXPO = "expo";
  private static final String GRILL = "grill";
  private static final String FRYER = "fryer";

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private TransactionTemplate transactions;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private OrderPlacement placement;
  @Autowired private CacheManager caches;

  private Tenant tenant;
  private UUID location;
  private UUID staffId;
  private ApiSession staff;
  private ApiSession manager;

  /** The dish each station makes, and the one that is for expo alone. */
  private final Map<String, UUID> dishes = new HashMap<>();

  private final Map<String, UUID> stations = new HashMap<>();

  private UUID mains;

  @BeforeEach
  void openKitchen() {
    tenant = newTenant();
    location =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(
                    status -> locations.save(CheckoutE2eIT.openLocation("main-street")).getId()));
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              mains = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
              for (String name : List.of(GRILL, FRYER, EXPO)) {
                dishes.put(
                    name,
                    items
                        .save(MenuItem.brandWide(mains, name, "", BigDecimal.TEN, dishes.size()))
                        .getId());
              }
              return null;
            }));
    staff = signedIn(Role.STAFF);
    manager = signedIn(Role.MANAGER);
    JsonNode setup =
        json(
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
                        List.of(station(GRILL), station(FRYER))),
                    headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
                .expectStatus()
                .isOk());
    setup.get("stations").forEach(row -> stations.put(row.get("name").asString(), id(row, "id")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = SCENARIOS, numLinesToSkip = 1)
  void ticket(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(SCENARIOS);
    UUID order = order(words(columns, row, "dishes", "\\|"));

    words(columns, row, "steps", ";").forEach(step -> run(order, step));

    assertThat(shows(GRILL, order)).as(GRILL).isEqualTo(columns.get(row, GRILL));
    assertThat(shows(FRYER, order)).as(FRYER).isEqualTo(columns.get(row, FRYER));
    assertThat(shows(EXPO, order)).as(EXPO).isEqualTo(columns.get(row, EXPO));
    assertThat(json(staff.get("/api/v1/orders/" + order)).get("status").asString())
        .isEqualTo(columns.get(row, "status"));
    JsonNode ticket = ticketOf(order);
    assertThat(done(ticket)).isEqualTo(words(columns, row, "done", "\\|"));
    assertThat(ticket.path("allStationsDone").asBoolean(false))
        .isEqualTo(Boolean.parseBoolean(columns.get(row, "all_stations_done")));
  }

  @Test
  void ticket_saysWhatToCook_andNotHowToReachTheGuest() {
    Map<String, Object> burger = new HashMap<>(line(GRILL));
    burger.put("specialInstructions", "No onions");
    UUID order =
        place(
            Map.of(
                "fulfillment",
                "FOR_HERE",
                "label",
                "Table 4",
                "lines",
                List.of(burger),
                "guest",
                Map.of("name", "Dana", "phone", "+12125550123")));

    JsonNode ticket = ticketOf(order);

    assertThat(ticket.get("channel").asString()).isEqualTo("TILL");
    assertThat(ticket.get("label").asString()).isEqualTo("Table 4");
    assertThat(ticket.get("customerName").asString()).isEqualTo("Dana");
    assertThat(ticket.toString()).doesNotContain("+12125550123");
    JsonNode line = ticket.get("lines").get(0);
    assertThat(line.get("itemName").asString()).isEqualTo(GRILL);
    assertThat(line.get("quantity").asInt()).isEqualTo(1);
    assertThat(line.get("specialInstructions").asString()).isEqualTo("No onions");
    assertThat(id(line, "stationId")).isEqualTo(stations.get(GRILL));
    assertThat(ticket.get("stations").get(0).get("name").asString()).isEqualTo(GRILL);
  }

  @Test
  void line_showsTheIconAndColorItsDishOrCategoryHasNow() {
    ApiSession owner = signedIn(Role.OWNER);
    UUID order = order(List.of(GRILL, FRYER));
    assertThat(looks(order)).containsExactly("none none", "none none");

    // An order that is already in the kitchen follows the menu.
    look(owner, "categories/" + mains, "FLAME", "ORANGE").expectStatus().isOk();
    assertThat(looks(order)).containsExactly("FLAME ORANGE", "FLAME ORANGE");

    // A dish's own choice wins, each part for itself.
    look(owner, "items/" + dishes.get(FRYER), null, "GREEN").expectStatus().isOk();
    assertThat(looks(order)).containsExactly("FLAME ORANGE", "FLAME GREEN");
    look(owner, "items/" + dishes.get(FRYER), "FISH", null).expectStatus().isOk();
    assertThat(looks(order)).containsExactly("FLAME ORANGE", "FISH ORANGE");

    look(owner, "categories/" + mains, null, null).expectStatus().isOk();
    assertThat(looks(order)).containsExactly("none none", "FISH none");
    assertThat(text(kitchenScreen().get(path("kitchen-tickets")))).contains("FISH");

    look(owner, "categories/" + mains, "SKULL", null).expectStatus().isBadRequest();
    look(staff, "categories/" + mains, "STAR", null).expectStatus().isForbidden();
  }

  @Test
  void dishThatTakesLonger_startsAtItsStationSooner() {
    startSooner(GRILL, 15);
    UUID both = place(tonight(GRILL, FRYER));
    UUID quick = place(tonight(GRILL));
    kitchenStartsIn(both, Duration.ofMinutes(10));
    kitchenStartsIn(quick, Duration.ofMinutes(10));
    // Nothing takes longer yet.
    assertThat(list(at(GRILL))).isEmpty();

    takesLonger(signedIn(Role.OWNER), "items/" + dishes.get(GRILL), true);

    assertThat(list(at(GRILL))).containsExactlyInAnyOrder(both, quick);
    assertThat(list(at(FRYER))).isEmpty();
    assertThat(list("?")).isEmpty();
    JsonNode ticket =
        json(staff.get(path("kitchen-tickets?later=true")))
            .valueStream()
            .filter(row -> id(row, "orderId").equals(both))
            .findFirst()
            .orElseThrow();
    assertThat(ticket.get("lines").valueStream().map(line -> line.get("slow").asBoolean()))
        .containsExactly(true, false);
    JsonNode grill = ticket.get("stations").get(0);
    // A quarter of an hour sooner was before the guest ordered, and no cook could start then.
    assertThat(grill.get("kitchenAt")).isEqualTo(ticket.get("placedAt"));
    assertThat(ticket.get("stations").get(1).hasNonNull("kitchenAt")).isFalse();

    kitchenStartsIn(both, Duration.ofMinutes(20));
    assertThat(list(at(GRILL))).containsExactly(quick);
  }

  @Test
  void dish_takesLongerWhenItsCategoryDoes_unlessItSaysOtherwise() {
    ApiSession owner = signedIn(Role.OWNER);
    UUID order = order(List.of(GRILL, FRYER));
    assertThat(slow(order)).containsExactly(false, false);

    takesLonger(owner, "categories/" + mains, true);
    assertThat(slow(order)).containsExactly(true, true);
    takesLonger(owner, "items/" + dishes.get(FRYER), false);
    assertThat(slow(order)).containsExactly(true, false);
    takesLonger(owner, "items/" + dishes.get(FRYER), null);
    assertThat(slow(order)).containsExactly(true, true);
    takesLonger(owner, "categories/" + mains, null);
    assertThat(slow(order)).containsExactly(false, false);
  }

  private List<Boolean> slow(UUID order) {
    return ticketOf(order)
        .get("lines")
        .valueStream()
        .map(line -> line.get("slow").asBoolean())
        .toList();
  }

  private static void takesLonger(ApiSession session, String of, Boolean slow) {
    Map<String, Object> patch = new HashMap<>();
    patch.put("kitchenSlow", slow);
    patch(session, of, patch).expectStatus().isOk();
  }

  /**
   * Gives a station minutes of its own; an admin that doesn't know them leaves them as they are.
   */
  private void startSooner(String name, int minutes) {
    Map<String, Object> changed = new HashMap<>(station(name));
    changed.put("id", stations.get(name));
    changed.put("earlyMinutes", minutes);
    Map<String, Object> other = new HashMap<>(station(FRYER));
    other.put("id", stations.get(FRYER));
    Map<String, Object> setup =
        new HashMap<>(
            Map.of(
                "lateYellowMinutes", 8, "lateRedMinutes", 15, "stations", List.of(changed, other)));
    save(setup, "\"1\"").expectStatus().isOk();
    changed.remove("earlyMinutes");
    JsonNode saved = json(save(setup, "\"2\"").expectStatus().isOk());
    assertThat(saved.get("stations").valueStream().map(row -> row.get("earlyMinutes").asInt()))
        .containsExactly(minutes, 0);
    changed.put("earlyMinutes", 121);
    save(setup, "\"3\"").expectStatus().isBadRequest();
  }

  private ResponseSpec save(Map<String, Object> setup, String version) {
    return manager.send(
        HttpMethod.PUT,
        path("kitchen-setup"),
        setup,
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private Map<String, Object> tonight(String... names) {
    return Map.of(
        "fulfillment",
        "PICKUP",
        "requestedTime",
        Instant.now().plus(5, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES),
        "lines",
        List.of(names).stream().map(this::line).toList());
  }

  @Test
  void orderForLater_isListedFromItsKitchenTime_orWhenAskedFor() {
    Instant tonight = Instant.now().plus(5, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES);
    UUID order =
        place(
            Map.of(
                "fulfillment", "PICKUP", "requestedTime", tonight, "lines", List.of(line(GRILL))));

    assertThat(list("?")).isEmpty();
    assertThat(list("?later=true")).containsExactly(order);

    schemaOwner
        .jdbc()
        .sql("update orders set kitchen_at = now() - interval '1 minute' where id = :id")
        .param("id", order)
        .update();
    assertThat(list("?")).containsExactly(order);
  }

  @Test
  void orderForLater_canBeStartedEarly_andIsThenOnTheBoard() {
    Instant tonight = Instant.now().plus(3, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES);
    UUID order =
        place(
            Map.of(
                "fulfillment", "PICKUP", "requestedTime", tonight, "lines", List.of(line(GRILL))));

    JsonNode started = json(start(staff, order).expectStatus().isOk());

    assertThat(started.get("status").asString()).isEqualTo("PREPARING");
    assertThat(Instant.parse(started.get("kitchenAt").asString())).isBefore(tonight);
    assertThat(list("?")).containsExactly(order);
  }

  /** A start can't be taken back, so a press on an order for another day doesn't count. */
  @Test
  void orderForMuchLater_isNotStarted_untilFourHoursBeforeItsKitchenTime() {
    UUID order = placedForTonight();

    kitchenStartsIn(order, Duration.ofDays(1));
    refused(start(staff, order), 409, "ORDER_NOT_IN_KITCHEN");
    kitchenStartsIn(order, Duration.ofMinutes(4 * 60 + 5));
    refused(start(staff, order), 409, "ORDER_NOT_IN_KITCHEN");
    JsonNode waiting = json(staff.get(path("kitchen-tickets?later=true"))).get(0);
    assertThat(waiting.get("status").asString()).isEqualTo("CONFIRMED");

    kitchenStartsIn(order, Duration.ofMinutes(4 * 60 - 5));
    JsonNode started = json(start(staff, order).expectStatus().isOk());
    assertThat(started.get("status").asString()).isEqualTo("PREPARING");
  }

  /** Expo's bump tells the customer that the food is ready, so it has the limit of a start. */
  @Test
  void orderForMuchLater_isNotMadeReadyByExpo_untilFourHoursBeforeItsKitchenTime() {
    UUID order = placedForTonight();

    kitchenStartsIn(order, Duration.ofDays(1));
    refused(bump(staff, order, EXPO), 409, "ORDER_NOT_IN_KITCHEN");
    kitchenStartsIn(order, Duration.ofMinutes(4 * 60 + 5));
    refused(bump(kitchenScreen(), order, EXPO), 409, "ORDER_NOT_IN_KITCHEN");
    JsonNode waiting = json(staff.get(path("kitchen-tickets?later=true"))).get(0);
    assertThat(waiting.get("status").asString()).isEqualTo("CONFIRMED");
    assertThat(waiting.hasNonNull("bumpedAt")).isFalse();

    kitchenStartsIn(order, Duration.ofMinutes(4 * 60 - 5));
    JsonNode ready = json(bump(staff, order, EXPO).expectStatus().isOk());
    assertThat(ready.get("status").asString()).isEqualTo("READY_FOR_PICKUP");
  }

  /** Staff can move an order they took to another day, also after the kitchen started it. */
  @Test
  void startedOrder_movedToAnotherDay_isNotMadeReadyByExpo() {
    UUID order = placedForTonight();
    kitchenStartsIn(order, Duration.ofHours(1));
    start(staff, order).expectStatus().isOk();
    kitchenStartsIn(order, Duration.ofDays(1));

    refused(bump(staff, order, EXPO), 409, "ORDER_NOT_IN_KITCHEN");

    status(order, "READY_FOR_PICKUP");
    bump(staff, order, EXPO).expectStatus().isOk();
  }

  /** Catering cooked a day ahead: a station may finish its part, and staff send the order early. */
  @Test
  void orderForMuchLater_madeAhead_isFinishedOnceStaffSentItToTheKitchen() {
    UUID order = placedForTonight();
    kitchenStartsIn(order, Duration.ofDays(1));

    JsonNode cooked = json(bump(staff, order, GRILL).expectStatus().isOk());
    assertThat(cooked.get("status").asString()).isEqualTo("CONFIRMED");
    assertThat(cooked.get("allStationsDone").asBoolean()).isTrue();

    status(order, "PREPARING");
    JsonNode ready = json(bump(staff, order, EXPO).expectStatus().isOk());
    assertThat(ready.get("status").asString()).isEqualTo("READY_FOR_PICKUP");
  }

  /** The limit is the kitchen screens': from the order itself, staff decide. */
  @Test
  void orderForMuchLater_madeReadyFromTheOrderItself_isClearedByExpo() {
    UUID order = placedForTonight();
    kitchenStartsIn(order, Duration.ofDays(1));

    status(order, "READY_FOR_PICKUP");

    JsonNode cleared = json(bump(staff, order, EXPO).expectStatus().isOk());
    assertThat(cleared.get("status").asString()).isEqualTo("READY_FOR_PICKUP");
    assertThat(cleared.get("bumpedAt").asString()).isNotEmpty();
  }

  @Test
  void orderForLater_cancelledBeforeTheKitchenStarts_isNeverListed() {
    Instant tonight = Instant.now().plus(5, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES);
    UUID order =
        place(
            Map.of(
                "fulfillment", "PICKUP", "requestedTime", tonight, "lines", List.of(line(GRILL))));

    status(order, "CANCELLED");

    assertThat(list("?later=true")).isEmpty();
  }

  @Test
  void cancelledOrder_saysWhen_onEveryScreenThatStillShowsIt() {
    UUID cancelled = order(List.of(GRILL));
    UUID cooking = order(List.of(GRILL));
    Instant before = Instant.now().minusMillis(1);

    status(cancelled, "CANCELLED");

    for (String screen : List.of(GRILL, EXPO)) {
      JsonNode tickets = json(staff.get(path("kitchen-tickets" + at(screen))));
      assertThat(tickets.valueStream().map(ticket -> id(ticket, "orderId")))
          .containsExactly(cancelled, cooking);
      assertThat(Instant.parse(tickets.get(0).get("cancelledAt").asString()))
          .isBetween(before, Instant.now());
      assertThat(tickets.get(1).hasNonNull("cancelledAt")).isFalse();
    }
  }

  @Test
  void twoBumpsAtOnce_makeTheOrderReadyOnce() throws Exception {
    UUID order = order(List.of(GRILL, FRYER));
    List<Future<Integer>> answers = new ArrayList<>();
    try (ExecutorService screens = Executors.newVirtualThreadPerTaskExecutor()) {
      for (ApiSession screen : List.of(staff, manager, staff, manager)) {
        answers.add(
            screens.submit(
                () -> bump(screen, order, EXPO).returnResult(Void.class).getStatus().value()));
      }
    }

    for (Future<Integer> answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
    JsonNode history = json(staff.get("/api/v1/orders/" + order)).get("history");
    assertThat(history.valueStream().filter(entry -> "READY".equals(entry.get("to").asString())))
        .hasSize(1);
  }

  @Test
  void pairedKitchenScreen_worksOnItsLocationsTickets_withoutNamingPerson() {
    ApiSession screen = kitchenScreen();
    UUID order = order(List.of(GRILL));

    screen.get(path("kitchen-tickets")).expectStatus().isOk();
    start(screen, order).expectStatus().isOk();
    bump(screen, order, GRILL).expectStatus().isOk();
    bump(screen, order, EXPO).expectStatus().isOk();

    JsonNode history = json(staff.get("/api/v1/orders/" + order)).get("history");
    JsonNode started = history.get(2);
    assertThat(started.get("to").asString()).isEqualTo("PREPARING");
    assertThat(started.hasNonNull("changedBy")).isFalse();
    assertThat(started.get("reason").asString()).isEqualTo("Started on a kitchen screen.");
    JsonNode ready = history.get(3);
    assertThat(ready.get("to").asString()).isEqualTo("READY");
    assertThat(ready.hasNonNull("changedBy")).isFalse();
    assertThat(ready.get("reason").asString()).isEqualTo("Marked ready on a kitchen screen.");
  }

  @Test
  void ticketPutFirst_isFirstOnEveryScreen_untilItIsPutBack() {
    UUID early = order(List.of(GRILL, FRYER));
    UUID late = order(List.of(GRILL, FRYER));
    ApiSession screen = kitchenScreen();

    JsonNode first = json(prioritize(screen, late, true).expectStatus().isOk());

    assertThat(first.get("priority").asBoolean()).isTrue();
    assertThat(ticketOf(early).get("priority").asBoolean()).isFalse();
    for (String each : List.of(GRILL, FRYER, EXPO)) {
      assertThat(list(at(each))).as(each).containsExactly(late, early);
    }

    prioritize(staff, late, false).expectStatus().isOk();

    assertThat(list("?")).containsExactly(early, late);
    assertThat(ticketOf(late).get("status").asString()).isEqualTo("CONFIRMED");
  }

  @Test
  void ticketPutFirst_staysFirst_whenAnotherStationFinishesOrExpoRecallsIt() {
    UUID early = order(List.of(GRILL, FRYER));
    UUID late = order(List.of(GRILL, FRYER));
    prioritize(staff, late, true).expectStatus().isOk();

    bump(staff, late, GRILL).expectStatus().isOk();
    assertThat(list(at(FRYER))).containsExactly(late, early);

    bump(staff, late, EXPO).expectStatus().isOk();
    change(staff, late, "recall", EXPO).expectStatus().isOk();
    assertThat(list("?")).containsExactly(late, early);
  }

  @Test
  void ticket_standsWhereCooksPutIt_onEveryScreen_andNewOnesGoToTheEnd() {
    UUID a = order(List.of(GRILL, FRYER));
    UUID b = order(List.of(GRILL));
    UUID c = order(List.of(GRILL, FRYER));
    ApiSession screen = kitchenScreen();

    JsonNode moved = json(move(screen, c, null).expectStatus().isOk());
    assertThat(moved.get("place").asDouble()).isLessThan(ticketOf(a).get("place").asDouble());
    assertThat(list("?")).containsExactly(c, a, b);
    assertThat(list(at(FRYER))).containsExactly(c, a);

    move(staff, c, a).expectStatus().isOk();
    assertThat(list("?")).containsExactly(a, c, b);
    move(staff, a, b).expectStatus().isOk();
    assertThat(list("?")).containsExactly(c, b, a);
    move(staff, a, a).expectStatus().isOk();
    UUID d = order(List.of(GRILL));
    assertThat(list("?")).containsExactly(c, b, a, d);

    // What a cook put first stays above the others, and moves among its own.
    prioritize(staff, b, true).expectStatus().isOk();
    move(staff, d, b).expectStatus().isOk();
    assertThat(list("?")).containsExactly(b, d, c, a);
    move(staff, b, c).expectStatus().isOk();
    assertThat(list("?")).containsExactly(b, d, c, a);
  }

  @Test
  void movedTicket_standsByItsTimeAgain_onceTheOrderIsForAnother() {
    UUID a = place(tonight(GRILL));
    UUID b = place(tonight(GRILL));
    kitchenStartsIn(a, Duration.ofMinutes(-20));
    kitchenStartsIn(b, Duration.ofMinutes(-10));
    move(staff, b, null).expectStatus().isOk();
    assertThat(list("?")).containsExactly(b, a);

    kitchenStartsIn(b, Duration.ofMinutes(-5));

    assertThat(list("?")).containsExactly(a, b);
  }

  @Test
  void ticket_isNotPutBehindOneThatLeftTheBoard() {
    UUID a = order(List.of(GRILL));
    UUID b = order(List.of(GRILL));
    bump(staff, a, EXPO).expectStatus().isOk();

    refused(move(staff, b, a), 409, "ORDER_NOT_IN_KITCHEN");
    refused(move(staff, UUID.randomUUID(), b), 404, "ORDER_NOT_FOUND");
    move(staff, b, null).expectStatus().isOk();
    assertThat(list("?")).containsExactly(b);
  }

  private ResponseSpec move(ApiSession session, UUID order, UUID after) {
    Map<String, Object> place = new HashMap<>();
    place.put("afterOrderId", after);
    return session.send(
        HttpMethod.PUT, path("kitchen-tickets/%s/place".formatted(order)), place, headers -> {});
  }

  @Test
  void startAndBumpByPerson_areInTheOrdersHistory() {
    UUID order = order(List.of(GRILL));

    start(staff, order).expectStatus().isOk();
    bump(staff, order, EXPO).expectStatus().isOk();

    JsonNode history = json(staff.get("/api/v1/orders/" + order)).get("history");
    assertThat(history.get(2).get("to").asString()).isEqualTo("PREPARING");
    assertThat(history.get(2).get("changedBy").asString()).isEqualTo(staffId.toString());
    assertThat(history.get(3).get("changedBy").asString()).isEqualTo(staffId.toString());
  }

  @Test
  void line_showsHowSpicyItWasOrdered_asTheMenuHasItNow() {
    ApiSession owner = signedIn(Role.OWNER);
    JsonNode group =
        json(
            owner
                .post(
                    "/api/v1/menu/modifier-groups",
                    Map.of(
                        "name",
                        "Spice level",
                        "minChoices",
                        0,
                        "maxChoices",
                        1,
                        "choices",
                        List.of(Map.of("name", "Mild"), Map.of("name", "Hot"))))
                .expectStatus()
                .isCreated());
    JsonNode hot = group.get("choices").get(1);
    assertThat(group.get("choices").get(0).get("spiceLevel").asInt()).isZero();
    assertThat(hot.get("spiceLevel").asInt()).isEqualTo(3);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/modifier-groups".formatted(dishes.get(GRILL)),
            Map.of("groupIds", List.of(id(group, "id"))),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    Map<String, Object> chosen = new HashMap<>(line(GRILL));
    chosen.put("choiceIds", List.of(id(hot, "id")));
    Map<String, Object> typed = new HashMap<>(line(FRYER));
    typed.put("specialInstructions", "Medium");
    UUID order = place(Map.of("fulfillment", "FOR_HERE", "lines", List.of(chosen, typed)));

    assertThat(spice(order)).containsExactly(3, 1);

    String choice = "modifier-groups/%s/choices/%s".formatted(id(group, "id"), id(hot, "id"));
    patch(owner, choice, Map.of("spiceLevel", 2)).expectStatus().isOk();
    assertThat(spice(order)).containsExactly(2, 1);
    patch(owner, choice, Map.of("spiceLevel", 4)).expectStatus().isBadRequest();
    // No chilis anywhere on the menu: the restaurant doesn't use them.
    patch(owner, choice, Map.of("spiceLevel", 0)).expectStatus().isOk();
    assertThat(spice(order)).containsExactly(0, 0);
    patch(owner, choice, Map.of("spiceLevel", 3)).expectStatus().isOk();

    JsonNode archived =
        json(
            owner
                .send(
                    HttpMethod.POST,
                    "/api/v1/menu/modifier-groups/%s/archive".formatted(id(group, "id")),
                    null,
                    headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
                .expectStatus()
                .isOk());
    assertThat(archived.get("choices").size()).isEqualTo(2);
    // The dish keeps what was chosen for it; a note is read by the menu that there is now.
    assertThat(spice(order)).containsExactly(3, 0);
  }

  private List<Integer> spice(UUID order) {
    return ticketOf(order)
        .get("lines")
        .valueStream()
        .map(line -> line.get("spiceLevel").asInt())
        .toList();
  }

  @Test
  void expo_onlyClearsTheOrder_whenStaffMarkItReady() {
    assertThat(json(staff.get(path("kitchen-setup"))).get("expoMarksReady").asBoolean()).isTrue();
    Map<String, Object> setup = new HashMap<>(setupOfStations());
    setup.put("expoMarksReady", false);
    save(setup, "\"1\"").expectStatus().isOk();
    // An admin that doesn't know it leaves it as it is.
    setup.remove("expoMarksReady");
    JsonNode saved = json(save(setup, "\"2\"").expectStatus().isOk());
    assertThat(saved.get("expoMarksReady").asBoolean()).isFalse();
    UUID order = order(List.of(GRILL));

    JsonNode cleared = json(bump(staff, order, EXPO).expectStatus().isOk());

    assertThat(cleared.get("status").asString()).isEqualTo("PREPARING");
    assertThat(
            json(staff.get(path("kitchen-tickets")))
                .valueStream()
                .map(ticket -> ticket.get("orderId").asString()))
        .doesNotContain(order.toString());
    status(order, "READY");
    assertThat(json(staff.get("/api/v1/orders/" + order)).get("status").asString())
        .isEqualTo("READY");
  }

  private Map<String, Object> setupOfStations() {
    return Map.of(
        "lateYellowMinutes",
        8,
        "lateRedMinutes",
        15,
        "stations",
        stations.entrySet().stream()
            .map(station -> {
              Map<String, Object> same = new HashMap<>(station(station.getKey()));
              same.put("id", station.getValue());
              return same;
            })
            .toList());
  }

  @Test
  void whatIsNotTheirs_isRefused() {
    UUID order = order(List.of(GRILL));
    refused(bump(staff, order, FRYER), 422, "STATION_NOT_ON_ORDER");
    refused(bump(staff, UUID.randomUUID(), EXPO), 404, "ORDER_NOT_FOUND");
    refused(mark(order, UUID.randomUUID(), true), 404, "ORDER_NOT_FOUND");
    schemaOwner
        .jdbc()
        .sql("update orders set status = 'PENDING' where id = :id")
        .param("id", order)
        .update();
    refused(bump(staff, order, EXPO), 409, "ORDER_NOT_IN_KITCHEN");
    refused(start(staff, order), 409, "ORDER_NOT_IN_KITCHEN");
    refused(prioritize(staff, order, true), 409, "ORDER_NOT_IN_KITCHEN");
    assertThat(list("?")).isEmpty();

    UUID elsewhere =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(
                    status -> locations.save(CheckoutE2eIT.openLocation("harbor")).getId()));
    staff
        .get("/api/v1/locations/%s/kitchen-tickets".formatted(elsewhere))
        .expectStatus()
        .isForbidden();
    ApiSession owner = browser(tenant);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner.signIn(email, PASSWORD);
    refused(
        owner.post(
            "/api/v1/locations/%s/kitchen-tickets/%s/bump".formatted(elsewhere, order), Map.of()),
        404,
        "ORDER_NOT_FOUND");
  }

  /**
   * A guest's and a customer's order with every way to reach them filled in, and everything a
   * paired screen may call (KAN-383). It gets the name to call out and nothing else about them.
   */
  @Test
  void pairedKitchenScreen_isNeverToldHowToReachAnyone() {
    String customerEmail = newEmail();
    User customer = saveUser(tenant, customerEmail, Role.CUSTOMER);
    schemaOwner
        .jdbc()
        .sql("update users set phone = '+12125550177' where id = :id")
        .param("id", customer.getId())
        .update();
    UUID guests =
        placed(
            OrderFixtures.from(
                delivery(customer.getId(), "KS-1"),
                new OrderCustomer.Guest("Dana", OrderFixtures.GUEST_EMAIL, "+12125550166"),
                OrderSource.WEBSITE));
    UUID customers = placed(delivery(customer.getId(), "KS-2"));
    // Staff at the location do see all of it, so the search below looks for what is there.
    List<String> contacts =
        List.of(
            OrderFixtures.GUEST_EMAIL,
            customerEmail,
            "+12125550166",
            "+12125550177",
            "77 Hidden Ln",
            "Apt 9Z",
            "10299",
            "Gate code 4711");
    String asStaff =
        text(staff.get("/api/v1/orders/" + guests))
            + text(staff.get("/api/v1/orders/" + customers));
    assertThat(asStaff).contains(contacts);

    ApiSession screen = kitchenScreen();
    UUID line = id(json(screen.get(path("kitchen-tickets"))).get(0).get("lines").get(0), "lineId");
    UUID first = id(json(screen.get(path("kitchen-tickets"))).get(0), "orderId");
    UUID second = first.equals(guests) ? customers : guests;
    Map<String, String> answers = new LinkedHashMap<>();
    answers.put("device", text(screen.get("/api/v1/device")));
    answers.put("location", text(screen.get("/api/v1/locations/%s".formatted(location))));
    answers.put("menu", text(screen.get(path("menu"))));
    answers.put("stations", text(screen.get(path("kitchen-setup"))));
    answers.put("tickets", text(screen.get(path("kitchen-tickets?later=true"))));
    answers.put(
        "done",
        text(
            screen.send(
                HttpMethod.PUT,
                path("kitchen-tickets/%s/lines/%s/done".formatted(first, line)),
                Map.of("done", true),
                headers -> {})));
    answers.put("priority", text(prioritize(screen, first, true)));
    answers.put("place", text(move(screen, first, second)));
    answers.put("start", text(start(screen, first)));
    answers.put("bump", text(bump(screen, first, EXPO)));
    answers.put("bump of the other", text(bump(screen, second, EXPO)));
    answers.put("bumped", text(screen.get(path("kitchen-tickets/bumped"))));
    answers.put("recall", text(change(screen, first, "recall", EXPO)));

    assertThat(answers.get("tickets")).contains("Dana", "Ana");
    assertThat(answers.get("bumped")).contains("Dana", "Ana");
    assertThat(answers)
        .allSatisfy((call, answer) -> assertThat(answer).as(call).doesNotContain(contacts));
  }

  /** A delivery to an address nobody else in these tests has, with a note for the driver. */
  private NewOrder delivery(UUID customerId, String number) {
    return OrderFixtures.deliveredTo(
        OrderFixtures.customerDelivery(location, customerId, dishes.get(GRILL), number),
        new DeliveryAddress(
            "77 Hidden Ln", "Apt 9Z", "New York", "NY", "10299", "US", "Gate code 4711"));
  }

  /** Places an order that the location has accepted just now. */
  private UUID placed(NewOrder order) {
    UUID id =
        TwoTenants.as(tenant, () -> transactions.execute(status -> placement.place(order).getId()));
    schemaOwner
        .jdbc()
        .sql("update orders set placed_at = now(), status = 'CONFIRMED' where id = :id")
        .param("id", id)
        .update();
    return id;
  }

  private static String text(ResponseSpec response) {
    byte[] body = response.expectStatus().isOk().expectBody().returnResult().getResponseBody();
    return new String(body, StandardCharsets.UTF_8);
  }

  /** A screen paired to the location and signed in as itself. */
  private ApiSession kitchenScreen() {
    JsonNode paired =
        json(
            manager
                .post(
                    "/api/v1/admin/locations/%s/devices".formatted(location),
                    Map.of("name", "Grill screen", "kind", "KITCHEN"))
                .expectStatus()
                .isCreated());
    ApiSession screen = browser(tenant);
    screen
        .post("/api/v1/auth/device", Map.of("credential", paired.get("credential").asString()))
        .expectStatus()
        .isOk();
    return screen;
  }

  private static void refused(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  /** One step of a scenario, such as {@code bump grill}. */
  private void run(UUID order, String step) {
    String[] words = step.split(" ");
    switch (words[0]) {
      case "done", "undo" ->
          mark(order, lineOf(order, words[1]), "done".equals(words[0])).expectStatus().isOk();
      case "start" -> start(staff, order).expectStatus().isOk();
      case "bump" -> bump(staff, order, words[1]).expectStatus().isOk();
      case "recall" -> change(staff, order, "recall", words[1]).expectStatus().isOk();
      case "cancel" -> status(order, "CANCELLED");
      case "ready" -> status(order, "READY");
      case "serve" -> status(order, "SERVED");
      case "take-back" -> takeBack(manager, order).expectStatus().isOk();
      default -> throw new IllegalArgumentException(step);
    }
  }

  private void status(UUID order, String status) {
    manager
        .send(
            HttpMethod.PATCH,
            "/api/v1/orders/%s/status".formatted(order),
            Map.of("status", status, "reason", "The guest left"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
  }

  private static ResponseSpec takeBack(ApiSession by, UUID order) {
    return by.send(
        HttpMethod.POST,
        "/api/v1/orders/%s/status/undo".formatted(order),
        null,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  private ResponseSpec mark(UUID order, UUID line, boolean done) {
    return staff.send(
        HttpMethod.PUT,
        path("kitchen-tickets/%s/lines/%s/done".formatted(order, line)),
        Map.of("done", done),
        headers -> {});
  }

  private ResponseSpec prioritize(ApiSession session, UUID order, boolean priority) {
    return session.send(
        HttpMethod.PUT,
        path("kitchen-tickets/%s/priority".formatted(order)),
        Map.of("priority", priority),
        headers -> {});
  }

  private UUID placedForTonight() {
    Instant tonight = Instant.now().plus(5, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES);
    return place(
        Map.of("fulfillment", "PICKUP", "requestedTime", tonight, "lines", List.of(line(GRILL))));
  }

  /** Moves an order for later: the kitchen starts it after this time, for an hour after that. */
  private void kitchenStartsIn(UUID order, Duration wait) {
    OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plus(wait);
    schemaOwner
        .jdbc()
        .sql("update orders set kitchen_at = :start, requested_time = :wanted where id = :id")
        .param("start", start)
        .param("wanted", start.plusHours(1))
        .param("id", order)
        .update();
  }

  private ResponseSpec start(ApiSession session, UUID order) {
    return session.post(path("kitchen-tickets/%s/start".formatted(order)), Map.of());
  }

  private ResponseSpec bump(ApiSession session, UUID order, String screen) {
    return change(session, order, "bump", screen);
  }

  private ResponseSpec change(ApiSession session, UUID order, String change, String screen) {
    return session.post(
        path("kitchen-tickets/%s/%s%s".formatted(order, change, at(screen))), Map.of());
  }

  private String at(String screen) {
    return EXPO.equals(screen) ? "?" : "?stationId=" + stations.get(screen);
  }

  @Test
  void boardIsClearedTwoHoursAfterClosing_ofWhatNobodyBumped_andOrdersForLaterStay() {
    UUID leftover = order(List.of(GRILL));
    set(leftover, "placed_at = now() - INTERVAL '5 hours'");
    UUID afterHours = order(List.of(GRILL));
    set(afterHours, "placed_at = now() - INTERVAL '150 minutes'");
    UUID fresh = order(List.of(GRILL));
    UUID tomorrow = order(List.of(GRILL));
    set(
        tomorrow,
        "placed_at = now() - INTERVAL '5 hours', requested_time = now() + INTERVAL '20 hours',"
            + " kitchen_at = now() + INTERVAL '19 hours'");
    // Nothing ever closes here, so the last day shows.
    assertThat(list("")).containsExactlyInAnyOrder(leftover, afterHours, fresh);

    closedHoursAgo(1);
    assertThat(list("")).containsExactlyInAnyOrder(leftover, afterHours, fresh);

    closedHoursAgo(3);
    assertThat(list("")).containsExactly(fresh);
    assertThat(list(at(GRILL))).containsExactly(fresh);
    assertThat(list("?later=true")).containsExactlyInAnyOrder(fresh, tomorrow);
    assertThat(json(staff.get("/api/v1/orders/" + leftover)).get("status").asString())
        .isEqualTo("CONFIRMED");

    set(tomorrow, "kitchen_at = now() - INTERVAL '1 minute'");
    assertThat(list("")).containsExactlyInAnyOrder(fresh, tomorrow);
  }

  private void set(UUID order, String change) {
    schemaOwner
        .jdbc()
        .sql("UPDATE orders SET %s WHERE id = :id".formatted(change))
        .param("id", order)
        .update();
  }

  /** Opens every day for ten hours that ended this long ago. */
  private void closedHoursAgo(int hours) {
    LocalTime closing =
        LocalTime.now(ZoneId.of("America/New_York")).minusHours(hours).truncatedTo(MINUTES);
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location here = locations.findById(location).orElseThrow();
              here.replaceWeeklyHours(
                  Arrays.stream(DayOfWeek.values())
                      .map(day -> new OpeningWindow(day, closing.minusHours(10), closing))
                      .toList());
              return locations.save(here);
            }));
    caches.getCacheNames().forEach(name -> caches.getCache(name).clear());
  }

  private String shows(String screen, UUID order) {
    return list(at(screen)).contains(order) ? "OPEN" : "GONE";
  }

  private List<UUID> list(String query) {
    return json(staff.get(path("kitchen-tickets") + query).expectStatus().isOk())
        .valueStream()
        .map(row -> id(row, "orderId"))
        .toList();
  }

  /** The ticket as expo sees it, on its board or among what it bumped; empty when on neither. */
  private JsonNode ticketOf(UUID order) {
    for (String list : List.of("kitchen-tickets", "kitchen-tickets/bumped")) {
      for (JsonNode row : json(staff.get(path(list)).expectStatus().isOk())) {
        if (id(row, "orderId").equals(order)) {
          return row;
        }
      }
    }
    return JsonMapper.shared().createObjectNode();
  }

  private static ResponseSpec look(ApiSession session, String of, String icon, String color) {
    Map<String, Object> patch = new HashMap<>();
    patch.put("kitchenIcon", icon);
    patch.put("kitchenColor", color);
    return patch(session, of, patch);
  }

  private static ResponseSpec patch(ApiSession session, String of, Map<String, Object> patch) {
    return session.send(
        HttpMethod.PATCH,
        "/api/v1/menu/" + of,
        patch,
        headers -> {
          headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
          headers.set(HttpHeaders.IF_MATCH, "*");
        });
  }

  /** The icon and color of each line. */
  private List<String> looks(UUID order) {
    return ticketOf(order)
        .get("lines")
        .valueStream()
        .map(line -> line.path("icon").asString("none") + " " + line.path("color").asString("none"))
        .toList();
  }

  private UUID lineOf(UUID order, String dish) {
    return ticketOf(order)
        .get("lines")
        .valueStream()
        .filter(line -> dish.equals(line.get("itemName").asString()))
        .map(line -> id(line, "lineId"))
        .findFirst()
        .orElseThrow();
  }

  private static List<String> done(JsonNode ticket) {
    return ticket
        .path("lines")
        .valueStream()
        .filter(line -> line.get("done").asBoolean())
        .map(line -> line.get("itemName").asString())
        .toList();
  }

  private UUID order(List<String> names) {
    return place(
        Map.of("fulfillment", "FOR_HERE", "lines", names.stream().map(this::line).toList()));
  }

  private UUID place(Map<String, Object> order) {
    return id(
        json(
            staff
                .send(
                    HttpMethod.POST,
                    path("staff-orders"),
                    order,
                    headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()))
                .expectStatus()
                .isCreated()),
        "id");
  }

  private Map<String, Object> line(String dish) {
    return Map.of("itemId", dishes.get(dish), "quantity", 1);
  }

  private Map<String, Object> station(String name) {
    return Map.of(
        "name",
        name,
        "color",
        "#1f8a4c",
        "categoryIds",
        List.of(),
        "itemIds",
        List.of(dishes.get(name)));
  }

  private String path(String rest) {
    return "/api/v1/locations/%s/%s".formatted(location, rest);
  }

  private static List<String> words(
      ScenarioColumns columns, ArgumentsAccessor row, String column, String separator) {
    return columns.find(row, column).map(cell -> List.of(cell.split(separator))).orElse(List.of());
  }

  private static UUID id(JsonNode row, String field) {
    return UUID.fromString(row.get(field).asString());
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private ApiSession signedIn(Role role) {
    String email = newEmail();
    UUID user = saveUser(tenant, email, role).getId();
    if (role == Role.STAFF) {
      staffId = user;
    }
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), user, location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }
}

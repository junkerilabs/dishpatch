package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A manager sets up the kitchen's stations, and new orders carry them (KAN-369). */
class KitchenStationsE2eIT extends ApiE2eTest {

  private static final String GREEN = "#1f8a4c";
  private static final String USUAL = "usual mild=BLUE medium=ORANGE spicy=RED hot=RED";

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private SchemaOwner schemaOwner;

  private Tenant tenant;
  private UUID location;
  private UUID elsewhere;
  private OrderMenu menu;
  private UUID mains;
  private ApiSession manager;
  private ApiSession staff;

  @BeforeEach
  void openLocationWithMenu() {
    tenant = newTenant();
    location = saveLocation("main-street");
    elsewhere = saveLocation("harbor");
    menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    mains =
        TwoTenants.as(tenant, () -> items.findById(menu.burgerId()).orElseThrow().getCategoryId());
    manager = signedIn(Role.MANAGER);
    staff = signedIn(Role.STAFF);
  }

  @Test
  void locationWithoutStations_worksAsBefore() {
    ResponseSpec read = staff.get(path(location)).expectStatus().isOk();

    read.expectHeader().valueEquals(HttpHeaders.ETAG, "\"0\"");
    JsonNode setup = json(read);
    assertThat(setup.get("stations")).isEmpty();
    assertThat(setup.get("lateYellowMinutes").asInt()).isEqualTo(10);
    assertThat(setup.get("lateRedMinutes").asInt()).isEqualTo(20);
    assertThat(stationsOf(takeOrder())).containsExactly("", "");
  }

  @Test
  void newOrders_carryTheStationThatMakesEachLine_andKeepIt() {
    JsonNode saved =
        json(
            change("0", station(null, "Grill", mains, null), drinks(null))
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals(HttpHeaders.ETAG, "\"1\""));
    UUID grill = id(saved.get("stations").get(0));
    UUID drinks = id(saved.get("stations").get(1));
    assertThat(json(staff.get(path(location))).get("stations")).isEqualTo(saved.get("stations"));

    // The item's own station wins over its category's.
    String order = takeOrder();
    assertThat(stationsOf(order)).containsExactly("Grill", "Drinks");
    JsonNode listed = json(staff.get("/api/v1/orders")).get("orders").get(0).get("lines");
    assertThat(listed.get(0).get("station").get("id").asString()).isEqualTo(grill.toString());

    // The drinks station is removed, so its item goes to its category's; the grill is renamed.
    change("1", station(grill, "Hot line", mains, null)).expectStatus().isOk();

    assertThat(stationsOf(takeOrder())).containsExactly("Hot line", "Hot line");
    assertThat(stationsOf(order)).containsExactly("Grill", "Drinks");
    change("2", station(grill, "Hot line", mains, null), drinks(drinks))
        .expectStatus()
        .isEqualTo(422);

    // Without its category or itself at a station, a dish is for expo alone.
    change("2", station(grill, "Hot line", null, menu.colaId())).expectStatus().isOk();
    assertThat(stationsOf(takeOrder())).containsExactly("", "Hot line");
  }

  @Test
  void anotherLocationsKitchen_isItsOwn() {
    change("0", station(null, "Grill", mains, null)).expectStatus().isOk();

    ApiSession owner = signedIn(Role.OWNER);
    assertThat(json(owner.get(path(elsewhere))).get("stations")).isEmpty();
    staff.get(path(elsewhere)).expectStatus().isForbidden();
    put(manager, elsewhere, "0", setup()).expectStatus().isForbidden();
    put(staff, location, "1", setup()).expectStatus().isForbidden();
  }

  @Test
  void customer_doesNotSeeTheStations() {
    change("0", station(null, "Grill", mains, null)).expectStatus().isOk();
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);
    Map<String, Object> order =
        Map.of(
            "fulfillment",
            "PICKUP",
            "paymentMethod",
            "CASH_ON_PICKUP",
            "lines",
            List.of(line(menu.burgerId())));

    JsonNode placed =
        json(
            post(customer, "/api/v1/locations/%s/orders".formatted(location), order)
                .expectStatus()
                .isCreated());
    JsonNode listed = json(customer.get("/api/v1/orders")).get("orders").get(0);

    assertThat(placed.get("lines").get(0).hasNonNull("station")).isFalse();
    assertThat(listed.get("lines").get(0).hasNonNull("station")).isFalse();
    assertThat(stationsOf(placed.get("id").asString())).containsExactly("Grill");
  }

  @Test
  void setupThatChangedMeanwhile_isNotOverwritten() {
    change("0", station(null, "Grill", mains, null)).expectStatus().isOk();

    change("0", station(null, "Fryer", mains, null)).expectStatus().isEqualTo(412);
    manager
        .send(HttpMethod.PUT, path(location), setup(), headers -> {})
        .expectStatus()
        .isEqualTo(428);

    assertThat(json(staff.get(path(location))).get("stations").get(0).get("name").asString())
        .isEqualTo("Grill");
  }

  @Test
  void commentColors_areWhatTheManagerChose_andStayWhenLeftOut() {
    assertThat(comments()).isEqualTo(USUAL);

    chooseColors("0", "PURPLE", List.of(word(" Spicy ", "RED"), word("extra mild", "BLUE")))
        .expectStatus()
        .isOk();
    assertThat(comments()).isEqualTo("PURPLE Spicy=RED extra mild=BLUE");

    // An admin that doesn't know the colors sends the rest of the setup only.
    change("1", station(null, "Grill", mains, null)).expectStatus().isOk();
    assertThat(comments()).isEqualTo("PURPLE Spicy=RED extra mild=BLUE");

    chooseColors("2", null, List.of()).expectStatus().isOk();
    assertThat(comments()).isEqualTo("usual");
  }

  @Test
  void commentWord_withTwoColorsOrNone_isRefused() {
    chooseColors("0", null, List.of(word("Hot", "RED"), word("hot ", "BLUE")))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("KITCHEN_SETUP_INVALID");
    chooseColors("0", null, List.of(word(" ", "RED"))).expectStatus().isBadRequest();
    chooseColors("0", null, List.of(word("x".repeat(25), "RED"))).expectStatus().isBadRequest();
    chooseColors("0", null, List.of(Map.of("word", "hot"))).expectStatus().isBadRequest();
    chooseColors("0", "BLACK", List.of()).expectStatus().isBadRequest();
    chooseColors("0", null, Collections.nCopies(21, word("hot", "RED")))
        .expectStatus()
        .isBadRequest();

    assertThat(comments()).isEqualTo(USUAL);
  }

  @Test
  void setupThatMakesNoSense_isRefused_andChangesNothing() {
    refused(station(null, "Grill", mains, null), station(null, "grill ", null, null));
    refused(station(null, "Grill", mains, null), station(null, "Fryer", mains, null));
    refused(station(null, "Grill", UUID.randomUUID(), null));
    refused(station(null, "Grill", null, UUID.randomUUID()));
    refused(station(null, "Grill", null, itemOf(elsewhere)));
    refused(station(UUID.randomUUID(), "Grill", null, null));
    change("0", Map.of("name", "Grill", "color", "green", "categoryIds", List.of()))
        .expectStatus()
        .isBadRequest();
    change("0", station(null, "Gr\u0000ill", null, null)).expectStatus().isBadRequest();
    Map<String, Object> redFirst = new HashMap<>(setup());
    redFirst.put("lateRedMinutes", 5);
    put(manager, location, "0", redFirst).expectStatus().isBadRequest();

    assertThat(json(staff.get(path(location))).get("stations")).isEmpty();
  }

  private void refused(Object... stations) {
    change("0", stations)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("KITCHEN_SETUP_INVALID");
  }

  private ResponseSpec chooseColors(String version, String all, List<Map<String, String>> words) {
    Map<String, Object> setup = new HashMap<>(setup());
    setup.put("commentColor", all);
    setup.put("commentWords", words);
    return put(manager, location, version, setup);
  }

  private static Map<String, String> word(String word, String color) {
    return Map.of("word", word, "color", color);
  }

  /** The colors of the comments as staff read them. */
  private String comments() {
    JsonNode setup = json(staff.get(path(location)));
    return Stream.concat(
            Stream.of(setup.path("commentColor").asString("usual")),
            setup
                .get("commentWords")
                .valueStream()
                .map(row -> row.get("word").asString() + "=" + row.get("color").asString()))
        .collect(Collectors.joining(" "));
  }

  private ResponseSpec change(String version, Object... stations) {
    return put(manager, location, version, setup(stations));
  }

  private static Map<String, Object> setup(Object... stations) {
    return Map.of("lateYellowMinutes", 8, "lateRedMinutes", 15, "stations", List.of(stations));
  }

  private Map<String, Object> drinks(UUID id) {
    return station(id, "Drinks", null, menu.colaId());
  }

  private static Map<String, Object> station(UUID id, String name, UUID category, UUID item) {
    Map<String, Object> station = new HashMap<>();
    if (id != null) {
      station.put("id", id);
    }
    station.put("name", name);
    station.put("color", GREEN);
    station.put("categoryIds", category == null ? List.of() : List.of(category));
    station.put("itemIds", item == null ? List.of() : List.of(item));
    return station;
  }

  /** Takes an order for a burger and a cola at the till. */
  private String takeOrder() {
    Map<String, Object> order =
        Map.of(
            "fulfillment", "PICKUP", "lines", List.of(line(menu.burgerId()), line(menu.colaId())));
    return json(post(staff, "/api/v1/locations/%s/staff-orders".formatted(location), order)
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  /** The station of each line as staff read it, empty for none. */
  private List<String> stationsOf(String order) {
    return json(staff.get("/api/v1/orders/" + order).expectStatus().isOk())
        .get("lines")
        .valueStream()
        .map(line -> line.path("station").path("name").asString(""))
        .toList();
  }

  private UUID itemOf(UUID at) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                items
                    .save(MenuItem.forLocation(mains, at, "Chowder", "", BigDecimal.TEN, 2))
                    .getId()));
  }

  private UUID saveLocation(String slug) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location open = CheckoutE2eIT.openLocation(slug);
              CheckoutE2eIT.takeCash(open);
              return locations.save(open).getId();
            }));
  }

  private ApiSession signedIn(Role role) {
    String email = newEmail();
    UUID user = saveUser(tenant, email, role).getId();
    if (role != Role.OWNER) {
      TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), user, location);
    }
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static ResponseSpec put(
      ApiSession session, UUID at, String version, Map<String, Object> setup) {
    return session.send(
        HttpMethod.PUT,
        path(at),
        setup,
        headers -> headers.set(HttpHeaders.IF_MATCH, "\"%s\"".formatted(version)));
  }

  private static ResponseSpec post(ApiSession session, String path, Map<String, Object> order) {
    return session.send(
        HttpMethod.POST,
        path,
        order,
        headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()));
  }

  private static Map<String, Object> line(UUID item) {
    return Map.of("itemId", item, "quantity", 1);
  }

  private static String path(UUID at) {
    return "/api/v1/locations/%s/kitchen-setup".formatted(at);
  }

  private static UUID id(JsonNode row) {
    return UUID.fromString(row.get("id").asString());
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

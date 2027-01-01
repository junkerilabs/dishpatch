package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A manager chooses which stations each kitchen printer prints for (KAN-389). */
class StationPrintersE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private OrderLookup orders;

  private Tenant tenant;
  private UUID location;
  private UUID elsewhere;
  private OrderMenu menu;
  private ApiSession manager;
  private ApiSession staff;
  private String grill;
  private String drinks;

  @BeforeEach
  void openKitchenWithTwoStations() {
    tenant = newTenant();
    location = saveLocation("main-street");
    elsewhere = saveLocation("harbor");
    menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    manager = signedIn(Role.MANAGER);
    staff = signedIn(Role.STAFF);
    JsonNode stations =
        setUp("0", station(null, "Grill", menu.burgerId()), station(null, "Drinks", menu.colaId()))
            .get("stations");
    grill = stations.get(0).get("id").asString();
    drinks = stations.get(1).get("id").asString();
  }

  @Test
  void printer_isGivenStations_andKeepsThemUntilTheyChange() {
    String printer = addPrinter("KITCHEN");
    assertThat(stationsOf(json(staff.get(printer)))).isEmpty();

    assertThat(stationsOf(json(assign(printer, drinks, grill).expectStatus().isOk())))
        .containsExactly(grill, drinks);
    assertThat(stationsOf(json(assign(printer, drinks, drinks).expectStatus().isOk())))
        .containsExactly(drinks);

    assertThat(stationsOf(json(staff.get(printer)))).containsExactly(drinks);
    assertThat(stationsOf(json(staff.get(printers())).get("content").get(0)))
        .containsExactly(drinks);
    assertThat(stationsOf(json(assign(printer).expectStatus().isOk()))).isEmpty();
    assertThat(audited("PRINTER_STATIONS_CHANGED")).isEqualTo(3);
  }

  @Test
  void removedStation_noLongerCounts_soItsPrinterPrintsWholeOrdersAgain() {
    String printer = addPrinter("KITCHEN");
    assign(printer, drinks).expectStatus().isOk();

    setUp("1", station(grill, "Grill", menu.burgerId()));

    assertThat(stationsOf(json(staff.get(printer)))).isEmpty();
    refused(assign(printer, drinks));
  }

  @Test
  void stationsThatDontFit_areRefused_andChangeNothing() {
    String printer = addPrinter("KITCHEN");
    assign(printer, grill).expectStatus().isOk();

    refused(assign(addPrinter("RECEIPT"), grill));
    refused(assign(printer, grill, UUID.randomUUID().toString()));
    manager
        .send(HttpMethod.PUT, "%s/stations".formatted(printer), Map.of(), headers -> {})
        .expectStatus()
        .isBadRequest();
    assign(staff, printer, drinks).expectStatus().isForbidden();
    assign(manager, printer.replace(location.toString(), elsewhere.toString()), drinks)
        .expectStatus()
        .isForbidden();
    assign("%s/%s".formatted(printers(), UUID.randomUUID()), drinks).expectStatus().isNotFound();

    assertThat(stationsOf(json(staff.get(printer)))).containsExactly(grill);
  }

  @Test
  void anotherRestaurant_cannotChooseThem() {
    String printer = addPrinter("KITCHEN");
    Tenant other = newTenant();
    String email = newEmail();
    saveUser(other, email, Role.OWNER);
    ApiSession stranger = browser(other);
    stranger.signIn(email, PASSWORD);

    assign(stranger, printer).expectStatus().isNotFound();
  }

  @Test
  void oneStationsPart_isPrintedAgain_alsoWithoutPrinterOfItsOwn() {
    String order = takeOrder(menu.burgerId());
    String jobs = "/api/v1/locations/%s/orders/%s/print-jobs".formatted(location, order);
    reprint(jobs, "KITCHEN_TICKET", grill, 409, "NO_PRINTER_FOR_DOCUMENT");
    String printer = addPrinter("KITCHEN");
    claim(printer);
    assign(printer, drinks).expectStatus().isOk();
    reprint(jobs, "KITCHEN_TICKET", drinks, 422, "STATION_NOT_ON_ORDER");
    reprint(jobs, "CUSTOMER_RECEIPT", grill, 400, "VALIDATION_FAILED");

    staff
        .post(jobs, Map.of("document", "KITCHEN_TICKET", "stationId", grill))
        .expectStatus()
        .isAccepted();
  }

  /** A paired screen prints tickets and nothing else, and names no person (KAN-451). */
  @Test
  void kitchenScreen_printsTicket_onceForEachPress() {
    ApiSession screen = kitchenScreen();
    String order = takeOrder(menu.burgerId());
    String print = "/api/v1/locations/%s/kitchen-tickets/%s/print".formatted(location, order);
    screen.post(print, null).expectStatus().isEqualTo(409);
    claimAndAssign(grill);

    screen.post(print, null).expectStatus().isAccepted();
    assertThat(audited("ORDER_REPRINT_REQUESTED")).isEqualTo(1);
    screen.post(print + "?stationId=" + grill, null).expectStatus().isAccepted();
    assertThat(audited("ORDER_REPRINT_REQUESTED")).isEqualTo(2);
    screen.post(print + "?stationId=" + drinks, null).expectStatus().isEqualTo(422);
    screen
        .post(print.replace(order, UUID.randomUUID().toString()), null)
        .expectStatus()
        .isNotFound();

    screen
        .post(
            "/api/v1/locations/%s/orders/%s/print-jobs".formatted(location, order),
            Map.of("document", "CUSTOMER_RECEIPT"))
        .expectStatus()
        .isForbidden();
    assertThat(reprintsByScreen()).isEqualTo(2);
  }

  /** The kitchen has to read what staff took off, at the station that was making it. */
  @Test
  void orderChangedByStaff_keepsTheStationOfWhatCameOff() {
    claimAndAssign(grill);
    claimAndAssign(drinks);
    String order = takeOrder(menu.burgerId());

    manager
        .send(
            HttpMethod.PUT,
            "/api/v1/orders/%s/staff-order".formatted(order),
            Map.of(
                "fulfillment",
                "PICKUP",
                "lines",
                List.of(Map.of("itemId", menu.colaId(), "quantity", 1)),
                "takeOffReason",
                "Wrong dish"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();

    OrderView changed =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> orders.find(UUID.fromString(order)).orElseThrow()));
    assertThat(changed.lines())
        .extracting(OrderView.Line::itemName, line -> line.station().map(Station::name))
        .containsExactly(tuple("Cola", Optional.of("Drinks")));
    assertThat(changed.lastChange().orElseThrow().removed())
        .extracting(OrderView.Line::itemName, line -> line.station().map(Station::name))
        .containsExactly(tuple("Burger", Optional.of("Grill")));
    String jobs = "/api/v1/locations/%s/orders/%s/print-jobs".formatted(location, order);
    reprint(jobs, "KITCHEN_TICKET", grill, 422, "STATION_NOT_ON_ORDER");
    staff
        .post(jobs, Map.of("document", "KITCHEN_TICKET", "stationId", drinks))
        .expectStatus()
        .isAccepted();
  }

  private void claimAndAssign(String station) {
    String printer = addPrinter("KITCHEN");
    claim(printer);
    assign(printer, station).expectStatus().isOk();
  }

  private void reprint(String jobs, String document, String station, int status, String code) {
    staff
        .post(jobs, Map.of("document", document, "stationId", station))
        .expectStatus()
        .isEqualTo(status)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
  }

  private static void refused(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PRINTER_STATIONS_INVALID");
  }

  private ResponseSpec assign(String printer, String... stations) {
    return assign(manager, printer, stations);
  }

  private static ResponseSpec assign(ApiSession session, String printer, String... stations) {
    return session.send(
        HttpMethod.PUT,
        "%s/stations".formatted(printer),
        Map.of("stationIds", List.of(stations)),
        headers -> {});
  }

  private String printers() {
    return "/api/v1/locations/%s/printers".formatted(location);
  }

  private String addPrinter(String role) {
    String cpuId = "E2E%s".formatted(UUID.randomUUID().toString().replace("-", "").substring(0, 9));
    return manager
        .post(printers(), Map.of("cpuId", cpuId, "name", "Printer", "role", role))
        .expectStatus()
        .isCreated()
        .returnResult()
        .getResponseHeaders()
        .getLocation()
        .getPath();
  }

  private void claim(String printer) {
    schemaOwner
        .jdbc()
        .sql("update printers set claimed_at = now() where id = :id")
        .param("id", UUID.fromString(printer.substring(printer.lastIndexOf('/') + 1)))
        .update();
  }

  private int audited(String action) {
    return schemaOwner
        .jdbc()
        .sql("select count(*) from audit_events where action = :action and tenant_id = :tenant")
        .param("action", action)
        .param("tenant", tenant.getId())
        .query(Integer.class)
        .single();
  }

  private int reprintsByScreen() {
    return schemaOwner
        .jdbc()
        .sql(
            """
            select count(*) from audit_events
             where action = 'ORDER_REPRINT_REQUESTED' and tenant_id = :tenant
               and actor_type = 'DEVICE'
            """)
        .param("tenant", tenant.getId())
        .query(Integer.class)
        .single();
  }

  /** A kitchen screen paired to the location and signed in as itself. */
  private ApiSession kitchenScreen() {
    TestExtras.turnOn(schemaOwner.jdbc(), location);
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

  private JsonNode setUp(String version, Object... stations) {
    return json(
        manager
            .send(
                HttpMethod.PUT,
                "/api/v1/locations/%s/kitchen-setup".formatted(location),
                Map.of("lateYellowMinutes", 8, "lateRedMinutes", 15, "stations", stations),
                headers -> headers.set(HttpHeaders.IF_MATCH, "\"%s\"".formatted(version)))
            .expectStatus()
            .isOk());
  }

  private static Map<String, Object> station(String id, String name, UUID item) {
    Map<String, Object> station =
        Map.of(
            "name", name, "color", "#1f8a4c", "categoryIds", List.of(), "itemIds", List.of(item));
    if (id == null) {
      return station;
    }
    Map<String, Object> kept = new HashMap<>(station);
    kept.put("id", id);
    return kept;
  }

  private String takeOrder(UUID item) {
    return json(staff
            .send(
                HttpMethod.POST,
                "/api/v1/locations/%s/staff-orders".formatted(location),
                Map.of(
                    "fulfillment",
                    "PICKUP",
                    "lines",
                    List.of(Map.of("itemId", item, "quantity", 1))),
                headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()))
            .expectStatus()
            .isCreated())
        .get("id")
        .asString();
  }

  private static List<String> stationsOf(JsonNode printer) {
    return printer.get("stationIds").valueStream().map(JsonNode::asString).toList();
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
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), user, location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

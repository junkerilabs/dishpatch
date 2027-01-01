package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Staff take orders for walk-ins and callers at the locations they work at (KAN-367). */
class StaffOrderE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private SchemaOwner schemaOwner;

  private Tenant tenant;
  private UUID location;
  private OrderMenu menu;
  private UUID staffId;
  private ApiSession staff;

  @BeforeEach
  void openLocationWithMenu() {
    tenant = newTenant();
    location = saveLocation("main-street");
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    String email = newEmail();
    staffId = saveUser(tenant, email, Role.STAFF).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), staffId, location);
    staff = browser(tenant);
    staff.signIn(email, PASSWORD);
  }

  @Test
  void orderToEatIn_startsAcceptedAndUnpaid_andShowsInTheList() {
    Map<String, Object> order =
        Map.of("fulfillment", "FOR_HERE", "label", "Table 12", "lines", List.of(cola(2)));

    place(staff, location, "k-1", order)
        .expectStatus()
        .isCreated()
        .expectHeader()
        .exists("ETag")
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CONFIRMED")
        .jsonPath("$.payment")
        .isEqualTo("CASH_DUE")
        .jsonPath("$.fulfillment")
        .isEqualTo("FOR_HERE")
        .jsonPath("$.label")
        .isEqualTo("Table 12")
        .jsonPath("$.channel")
        .isEqualTo("TILL")
        .jsonPath("$.takenBy")
        .isEqualTo(staffId.toString())
        .jsonPath("$.deviceId")
        .doesNotExist()
        .jsonPath("$.customer")
        .doesNotExist()
        .jsonPath("$.history[1].to")
        .isEqualTo("CONFIRMED")
        // Two colas are 5.00, tax 0.40 and the restaurant fee 1.00. No online fee.
        .jsonPath("$.totals.serviceFee")
        .isEqualTo("0.00")
        .jsonPath("$.totals.total")
        .isEqualTo("6.40");

    JsonNode listed =
        json(staff.get("/api/v1/orders?channel=TILL&fulfillment=FOR_HERE").expectStatus().isOk());
    assertThat(listed.get("orders")).hasSize(1);
    assertThat(listed.get("orders").get(0).get("label").asString()).isEqualTo("Table 12");
  }

  @Test
  void orderToGo_keepsWhatTheGuestSaid() {
    Map<String, Object> order =
        Map.of(
            "fulfillment",
            "PICKUP",
            "lines",
            List.of(cola(1)),
            "guest",
            Map.of("name", "Dana", "phone", "+12125550123"));

    place(staff, location, "k-1", order)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.customer.name")
        .isEqualTo("Dana")
        .jsonPath("$.customer.phone")
        .isEqualTo("+12125550123")
        .jsonPath("$.customer.email")
        .doesNotExist();
    JsonNode listed = json(staff.get("/api/v1/orders?search=dana").expectStatus().isOk());
    assertThat(listed.get("orders").get(0).get("customerName").asString()).isEqualTo("Dana");

    // Without an email there is nobody to tell apart, so the order adds no customer.
    ApiSession owner = signedInOwner();
    JsonNode customers = json(owner.get("/api/v1/admin/customers").expectStatus().isOk());
    assertThat(customers.get("customers")).isEmpty();
  }

  /** The link's first version sends its copies as staff orders, with the name cut off. */
  @Test
  void copyOfAnotherTill_isReadable_andWhatStaffTypeStays() {
    Map<String, Object> copy =
        Map.of(
            "fulfillment",
            "PICKUP",
            "lines",
            List.of(cola(1)),
            "label",
            "Old POS 7001",
            "guest",
            Map.of("name", "CAL [."));
    Map<String, Object> typed =
        Map.of(
            "fulfillment", "PICKUP",
            "lines", List.of(cola(1)),
            "guest", Map.of("name", "Cal (regular)"));

    place(staff, location, "k-1", copy)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.customer.name")
        .isEqualTo("Cal");
    place(staff, location, "k-2", typed)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.customer.name")
        .isEqualTo("Cal (regular)");
  }

  @Test
  void sameKey_returnsTheFirstOrder() {
    Map<String, Object> order = Map.of("fulfillment", "PICKUP", "lines", List.of(cola(1)));

    String first = id(place(staff, location, "k-1", order));
    ResponseSpec again = place(staff, location, "k-1", order);

    again.expectHeader().valueEquals(IdempotentResponse.REPLAYED_HEADER, "true");
    assertThat(id(again)).isEqualTo(first);
    assertThat(id(place(staff, location, "k-2", order))).isNotEqualTo(first);
    Map<String, Object> changed = new HashMap<>(order);
    changed.put("label", "Table 4");
    place(staff, location, "k-1", changed).expectStatus().isEqualTo(422);
    staff.post(path(location), order).expectStatus().isBadRequest();
  }

  /** Nothing that only limits online ordering stops the counter. */
  @Test
  void pausedAndClosedLocation_withMinimum_stillTakesOrdersAtTheCounter() {
    changeLocation(here -> {
      here.acceptOrders(false);
      here.replaceWeeklyHours(List.of());
    });

    place(staff, location, "k-1", Map.of("fulfillment", "PICKUP", "lines", List.of(cola(1))))
        .expectStatus()
        .isCreated();
  }

  @Test
  void hiddenItem_isSoldByStaff_andSoldOutOneIsNot() {
    ApiSession owner = signedInOwner();
    setCola(owner, "HIDDEN");
    Map<String, Object> order = Map.of("fulfillment", "PICKUP", "lines", List.of(cola(1)));

    JsonNode shown = json(staff.get(locationPath(location) + "/menu").expectStatus().isOk());
    assertThat(itemNames(shown)).containsExactly("Burger");
    JsonNode sold = json(staff.get(locationPath(location) + "/staff-menu").expectStatus().isOk());
    assertThat(itemNames(sold)).containsExactly("Burger", "Cola");
    place(staff, location, "k-1", order).expectStatus().isCreated();

    setCola(owner, "SOLD_OUT");
    place(staff, location, "k-2", order)
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ITEM_SOLD_OUT");
  }

  @Test
  void pickupLater_waitsForTheKitchensTime() {
    Instant later = Instant.now().plus(3, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES);
    Map<String, Object> order =
        Map.of("fulfillment", "PICKUP", "lines", List.of(cola(1)), "requestedTime", later);

    String id = id(place(staff, location, "k-1", order));

    JsonNode upcoming = json(staff.get("/api/v1/orders/upcoming").expectStatus().isOk());
    assertThat(upcoming.get("orders").get(0).get("id").asString()).isEqualTo(id);
    Map<String, Object> past = new HashMap<>(order);
    past.put("requestedTime", Instant.now().minusSeconds(60));
    place(staff, location, "k-2", past)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REQUESTED_TIME_TOO_SOON");
    past.put("requestedTime", Instant.now().plus(800, ChronoUnit.DAYS));
    place(staff, location, "k-3", past)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REQUESTED_TIME_TOO_FAR_AHEAD");
    Map<String, Object> eatingIn = new HashMap<>(order);
    eatingIn.put("fulfillment", "FOR_HERE");
    place(staff, location, "k-4", eatingIn).expectStatus().isBadRequest();
    place(staff, location, "k-5", Map.of("fulfillment", "DELIVERY", "lines", List.of(cola(1))))
        .expectStatus()
        .isBadRequest();
  }

  @Test
  void quote_isWhatTheOrderCosts_andSavesNothing() {
    Map<String, Object> order = Map.of("fulfillment", "FOR_HERE", "lines", List.of(cola(3)));

    JsonNode quote =
        json(
            staff
                .post(locationPath(location) + "/staff-order-quotes", order)
                .expectStatus()
                .isOk());

    assertThat(json(staff.get("/api/v1/orders")).get("orders")).isEmpty();
    JsonNode placed = json(place(staff, location, "k-1", order));
    assertThat(quote.get("total").asString())
        .isEqualTo(placed.get("totals").get("total").asString());
  }

  @Test
  void anotherLocation_isNotFound_andCustomersCannotOrderHere() {
    UUID elsewhere = saveLocation("harbor");
    Map<String, Object> order = Map.of("fulfillment", "PICKUP", "lines", List.of(cola(1)));

    place(staff, elsewhere, "k-1", order).expectStatus().isNotFound();
    staff.post(locationPath(elsewhere) + "/staff-order-quotes", order).expectStatus().isNotFound();
    staff.get(locationPath(elsewhere) + "/staff-menu").expectStatus().isNotFound();
    ApiSession owner = signedInOwner();
    place(owner, elsewhere, "k-1", order).expectStatus().isCreated();
    place(owner, UUID.randomUUID(), "k-2", order).expectStatus().isNotFound();
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);
    place(customer, location, "k-1", order).expectStatus().isForbidden();
  }

  @Test
  void orderTakenOnPairedTill_namesTheTill() {
    staff
        .send(HttpMethod.PUT, "/api/v1/me/pin", Map.of("pin", "4071"), headers -> {})
        .expectStatus()
        .isNoContent();
    JsonNode paired =
        json(
            signedInOwner()
                .post(
                    "/api/v1/admin/locations/%s/devices".formatted(location),
                    Map.of("name", "Front counter", "kind", "TILL"))
                .expectStatus()
                .isCreated());
    ApiSession till = browser(tenant);
    till.post("/api/v1/auth/device", Map.of("credential", paired.get("credential").asString()))
        .expectStatus()
        .isOk();
    till.post("/api/v1/device/pin-sign-in", Map.of("pin", "4071")).expectStatus().isOk();
    Map<String, Object> order = Map.of("fulfillment", "PICKUP", "lines", List.of(cola(1)));

    place(till, location, "k-1", order)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.takenBy")
        .isEqualTo(staffId.toString())
        .jsonPath("$.deviceId")
        .isEqualTo(paired.get("device").get("id").asString());
  }

  private UUID saveLocation(String slug) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(
                status -> locations.save(CheckoutE2eIT.openLocation(slug)).getId()));
  }

  private void changeLocation(Consumer<Location> change) {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              change.accept(locations.findById(location).orElseThrow());
              return null;
            }));
  }

  private void setCola(ApiSession owner, String availability) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/availability".formatted(menu.colaId()),
            Map.of("availability", availability),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
  }

  private ApiSession signedInOwner() {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    return owner;
  }

  private Map<String, Object> cola(int quantity) {
    return Map.of("itemId", menu.colaId(), "quantity", quantity);
  }

  private static ResponseSpec place(
      ApiSession session, UUID at, String key, Map<String, Object> order) {
    return session.send(
        HttpMethod.POST, path(at), order, headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  private static List<String> itemNames(JsonNode menu) {
    return menu.get("categories")
        .get(0)
        .get("items")
        .valueStream()
        .map(item -> item.get("name").asString())
        .toList();
  }

  private static String id(ResponseSpec placed) {
    return json(placed.expectStatus().isCreated()).get("id").asString();
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private static String path(UUID at) {
    return locationPath(at) + "/staff-orders";
  }

  private static String locationPath(UUID at) {
    return "/api/v1/locations/" + at;
  }
}

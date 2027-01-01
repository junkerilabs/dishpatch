package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A restaurant with one location, a menu, and two paired tills where a staff member and a manager
 * enter their PINs (KAN-375 to KAN-377). Two colas to eat in come to 6.40.
 */
abstract class TillE2eTest extends ApiE2eTest {

  /** What two colas to eat in cost: 5.00, 0.40 tax and the 1.00 restaurant fee. */
  static final String TWO_COLAS = "6.40";

  static final String STAFF_PIN = "4071";
  static final String MANAGER_PIN = "925813";

  @Autowired LocationRepository locations;
  @Autowired TransactionTemplate transactions;
  @Autowired SchemaOwner schemaOwner;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;

  Tenant tenant;
  UUID location;
  OrderMenu menu;
  ApiSession owner;
  UUID staffId;
  UUID managerId;
  Till till;

  /** The staff member, who entered their PIN on the first till. */
  ApiSession cashier;

  /** The manager on the same till. */
  ApiSession manager;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = saveLocation("main-street");
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    staffId = personWithPin(Role.STAFF, STAFF_PIN);
    managerId = personWithPin(Role.MANAGER, MANAGER_PIN);
    till = pairTill("Front counter");
    cashier = onTill(till, STAFF_PIN);
    manager = onTill(till, MANAGER_PIN);
  }

  /**
   * A paired till.
   *
   * @param id the device
   * @param credential what it signs in with
   */
  record Till(UUID id, String credential) {}

  final UUID saveLocation(String slug) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(
                status -> locations.save(CheckoutE2eIT.openLocation(slug)).getId()));
  }

  final Till pairTill(String name) {
    JsonNode answer =
        json(
            owner
                .post(
                    "/api/v1/admin/locations/%s/devices".formatted(location),
                    Map.of("name", name, "kind", "TILL"))
                .expectStatus()
                .isCreated());
    return new Till(
        UUID.fromString(answer.get("device").get("id").asString()),
        answer.get("credential").asString());
  }

  final ApiSession onTill(Till at, String pin) {
    ApiSession session = browser(tenant);
    session
        .post("/api/v1/auth/device", Map.of("credential", at.credential()))
        .expectStatus()
        .isOk();
    session.post("/api/v1/device/pin-sign-in", Map.of("pin", pin)).expectStatus().isOk();
    return session;
  }

  /** A manager's approval of one action, asked for by whoever is on the till. */
  final String approval(ApiSession asking, String action) {
    return approval(asking, action, Map.of());
  }

  /**
   * A manager's approval of one action.
   *
   * @param more the {@code orderId} and {@code amount} it is about
   */
  final String approval(ApiSession asking, String action, Map<String, String> more) {
    Map<String, String> request = new HashMap<>(more);
    request.put("action", action);
    request.put("pin", MANAGER_PIN);
    return json(asking.post("/api/v1/device/approvals", request).expectStatus().isCreated())
        .get("id")
        .asString();
  }

  /** The owner lets staff take a dish off without a manager, also once the kitchen has it. */
  final void takeOffWithoutManager() {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/take-off-approval".formatted(location),
            Map.of("needed", false),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  final UUID personWithPin(Role role, String pin) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, role).getId();
    if (role != Role.OWNER) {
      TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), id, location);
    }
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    session
        .send(HttpMethod.PUT, "/api/v1/me/pin", Map.of("pin", pin), headers -> {})
        .expectStatus()
        .isNoContent();
    return id;
  }

  /** Somebody added with a name and a PIN and no email (KAN-495); their id. */
  final UUID employee(String name, String pin) {
    return UUID.fromString(
        json(owner
                .post(
                    "/api/v1/admin/users", Map.of("name", name, "pin", pin, "locationId", location))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString());
  }

  static void clockWithTips(ApiSession by, String cashTips) {
    String punches = "/api/v1/me/time-clock/punches";
    by.post(punches, Map.of("id", UUID.randomUUID(), "kind", "CLOCK_IN"))
        .expectStatus()
        .isCreated();
    by.post(punches, Map.of("id", UUID.randomUUID(), "kind", "CLOCK_OUT", "cashTips", cashTips))
        .expectStatus()
        .isCreated();
  }

  /** Pays an order, or a part of it, on the card machine. */
  static void payCard(ApiSession by, String order, String due, String tip) {
    withKey(
            by,
            "/api/v1/orders/%s/till-payments".formatted(order),
            Map.of("way", "CARD", "due", due, "tip", tip))
        .expectStatus()
        .isCreated();
  }

  final JsonNode openDrawer(ApiSession on, String openingFloat) {
    return json(
        on.post(drawers(), Map.of("openingFloat", openingFloat)).expectStatus().isCreated());
  }

  final String drawers() {
    return "/api/v1/locations/%s/drawer-sessions".formatted(location);
  }

  /** Two colas to eat in, taken by someone; the order's id. */
  final String takeOrder(ApiSession by) {
    return json(takeOrder(by, Map.of()).expectStatus().isCreated()).get("id").asString();
  }

  final ResponseSpec takeOrder(ApiSession by, Map<String, Object> more) {
    Map<String, Object> order = new HashMap<>();
    order.put("fulfillment", "FOR_HERE");
    order.put("lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 2)));
    order.putAll(more);
    return withKey(by, "/api/v1/locations/%s/staff-orders".formatted(location), order);
  }

  static ResponseSpec payCash(ApiSession by, String order, String given) {
    return withKey(by, "/api/v1/orders/%s/cash-payments".formatted(order), Map.of("given", given));
  }

  static ResponseSpec refundCash(ApiSession by, String order, String amount) {
    return withKey(
        by,
        "/api/v1/orders/%s/cash-refunds".formatted(order),
        Map.of("kind", "AMOUNT", "amount", amount, "reason", "Cold food"));
  }

  static ResponseSpec withKey(ApiSession by, String path, Object body) {
    return withKey(by, path, UUID.randomUUID().toString(), body);
  }

  static ResponseSpec withKey(ApiSession by, String path, String key, Object body) {
    return by.send(
        HttpMethod.POST, path, body, headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  static ResponseSpec move(ApiSession by, String order, Map<String, Object> body) {
    return by.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/status".formatted(order),
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }

  static JsonNode read(ApiSession by, String path) {
    return json(by.get(path).expectStatus().isOk());
  }

  static JsonNode order(ApiSession by, String order) {
    return read(by, "/api/v1/orders/" + order);
  }

  static void refused(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

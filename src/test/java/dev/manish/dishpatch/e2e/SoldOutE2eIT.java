package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

/** Whoever works at a location, and its paired devices, mark what it ran out of (KAN-368). */
class SoldOutE2eIT extends ApiE2eTest {

  private static final Map<String, Object> SOLD_OUT = Map.of("soldOut", true);
  private static final Map<String, Object> BACK = Map.of("soldOut", false);

  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private SchemaOwner schemaOwner;

  private Tenant tenant;
  private UUID location;
  private UUID elsewhere;
  private OrderMenu menu;
  private UUID staffId;
  private ApiSession staff;
  private ApiSession owner;

  @BeforeEach
  void openTwoLocationsWithMenu() {
    tenant = newTenant();
    location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    offer(menu.burgerId(), menu.cheeseId());
    String email = newEmail();
    staffId = saveUser(tenant, email, Role.STAFF).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), staffId, location);
    staff = signedIn(email);
    String owners = newEmail();
    saveUser(tenant, owners, Role.OWNER);
    owner = signedIn(owners);
  }

  @Test
  void sharedItem_isSoldOutAtTheirLocationOnly_andBack() {
    markItem(staff, location, menu.colaId(), SOLD_OUT).expectStatus().isNoContent();

    assertThat(isOffered(location, menu.colaId())).isFalse();
    assertThat(isOffered(elsewhere, menu.colaId())).isTrue();
    assertAudited("MENU_SOLD_OUT", "USER", staffId);

    markItem(staff, location, menu.colaId(), BACK).expectStatus().isNoContent();

    assertThat(isOffered(location, menu.colaId())).isTrue();
    assertAudited("MENU_BACK_IN_STOCK", "USER", staffId);
    // Nothing is left behind here, so the owner can still hide the item everywhere at once.
    setCola("HIDDEN");
    assertThat(menuItem(location, menu.colaId())).isNull();
  }

  @Test
  void itemSoldOutForTheBrand_comesBackWhereTheyStillHaveIt() {
    setCola("SOLD_OUT");

    markItem(staff, location, menu.colaId(), BACK).expectStatus().isNoContent();

    assertThat(isOffered(location, menu.colaId())).isTrue();
    assertThat(isOffered(elsewhere, menu.colaId())).isFalse();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void hiddenItem_staysHidden(boolean soldOut) {
    setCola("HIDDEN");

    markItem(staff, location, menu.colaId(), Map.of("soldOut", soldOut))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ITEM_HIDDEN");

    assertThat(menuItem(location, menu.colaId())).isNull();
  }

  @Test
  void priceOfTheLocation_isKept() {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/locations/%s".formatted(menu.colaId(), location),
            Map.of("price", "3.75"),
            headers -> {})
        .expectStatus()
        .isOk();

    markItem(staff, location, menu.colaId(), SOLD_OUT).expectStatus().isNoContent();
    markItem(staff, location, menu.colaId(), BACK).expectStatus().isNoContent();

    assertThat(menuItem(location, menu.colaId()).get("price").asString()).isEqualTo("3.75");
  }

  @Test
  void soldOutForToday_comesBackByItself() {
    Instant tomorrow = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

    markItem(staff, location, menu.colaId(), Map.of("soldOut", true, "until", tomorrow))
        .expectStatus()
        .isNoContent();

    assertThat(Instant.parse(menuItem(location, menu.colaId()).get("soldOutUntil").asString()))
        .isEqualTo(tomorrow);
    markItem(
            staff,
            location,
            menu.colaId(),
            Map.of("soldOut", true, "until", Instant.now().minusSeconds(60)))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_AVAILABILITY");
    markItem(staff, location, menu.colaId(), Map.of("soldOut", false, "until", tomorrow))
        .expectStatus()
        .isBadRequest();
  }

  @Test
  void locationsOwnItemAndChoice_areMarkedToo_andOnlyThere() {
    UUID special = saveSpecial();
    ModifierGroup sauces = saveSauces();
    UUID hot = sauces.getChoices().get(0).getId();
    offer(special, hot);

    markItem(staff, location, special, SOLD_OUT).expectStatus().isNoContent();
    markChoice(staff, location, hot, SOLD_OUT).expectStatus().isNoContent();

    assertThat(isOffered(location, special)).isFalse();
    assertThat(isChoiceOffered(location, hot)).isFalse();
    markItem(staff, location, special, BACK).expectStatus().isNoContent();
    markChoice(staff, location, hot, BACK).expectStatus().isNoContent();
    assertThat(isOffered(location, special)).isTrue();
    assertThat(isChoiceOffered(location, hot)).isTrue();
    // The other location does not sell them.
    markItem(owner, elsewhere, special, SOLD_OUT).expectStatus().isNotFound();
    markChoice(owner, elsewhere, hot, SOLD_OUT).expectStatus().isNotFound();
  }

  @Test
  void sharedChoice_isSoldOutAtTheirLocationOnly_andBack() {
    markChoice(staff, location, menu.cheeseId(), SOLD_OUT).expectStatus().isNoContent();
    markChoice(staff, location, menu.cheeseId(), SOLD_OUT).expectStatus().isNoContent();

    assertThat(isChoiceOffered(location, menu.cheeseId())).isFalse();
    assertThat(isChoiceOffered(elsewhere, menu.cheeseId())).isTrue();

    markChoice(staff, location, menu.cheeseId(), BACK).expectStatus().isNoContent();
    assertThat(isChoiceOffered(location, menu.cheeseId())).isTrue();
  }

  @Test
  void staff_changeNothingElse_andNothingAnywhereElse() {
    markItem(staff, elsewhere, menu.colaId(), SOLD_OUT).expectStatus().isForbidden();
    markChoice(staff, elsewhere, menu.cheeseId(), SOLD_OUT).expectStatus().isForbidden();
    markItem(staff, location, UUID.randomUUID(), SOLD_OUT).expectStatus().isNotFound();
    staff
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/availability".formatted(menu.colaId()),
            Map.of("availability", "HIDDEN"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isForbidden();

    assertThat(isOffered(elsewhere, menu.colaId())).isTrue();
    assertThat(isChoiceOffered(elsewhere, menu.cheeseId())).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"TILL", "KITCHEN"})
  void pairedDevice_marksItsOwnLocation_underItsOwnName(String kind) {
    JsonNode paired =
        json(
            owner
                .post(
                    "/api/v1/admin/locations/%s/devices".formatted(location),
                    Map.of("name", "Back wall", "kind", kind))
                .expectStatus()
                .isCreated());
    ApiSession device = browser(tenant);
    device
        .post("/api/v1/auth/device", Map.of("credential", paired.get("credential").asString()))
        .expectStatus()
        .isOk();

    markItem(device, location, menu.colaId(), SOLD_OUT).expectStatus().isNoContent();
    markChoice(device, location, menu.cheeseId(), SOLD_OUT).expectStatus().isNoContent();

    assertThat(isOffered(location, menu.colaId())).isFalse();
    assertAudited("MENU_SOLD_OUT", "DEVICE", id(paired.get("device")));
    markItem(device, elsewhere, menu.colaId(), SOLD_OUT).expectStatus().isForbidden();
  }

  private ApiSession signedIn(String email) {
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private UUID saveSpecial() {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              UUID mains = items.findById(menu.colaId()).orElseThrow().getCategoryId();
              return items
                  .save(
                      MenuItem.forLocation(
                          mains, location, "Goat curry", "", new BigDecimal("14.00"), 2))
                  .getId();
            }));
  }

  private ModifierGroup saveSauces() {
    ModifierGroup sauces = ModifierGroup.forLocation(location, "Sauces");
    sauces.addChoice("Hot", BigDecimal.ZERO);
    return TwoTenants.as(tenant, () -> transactions.execute(status -> groups.saveAndFlush(sauces)));
  }

  /** The menu shows only the groups that an item offers. */
  private void offer(UUID item, UUID choice) {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              UUID group = groups.findByChoice(choice).orElseThrow().getId();
              items.findById(item).orElseThrow().offerModifierGroups(List.of(group));
              return null;
            }));
  }

  private void setCola(String availability) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/availability".formatted(menu.colaId()),
            Map.of("availability", availability),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
  }

  private void assertAudited(String action, String actorType, UUID actor) {
    JsonNode entry =
        json(owner.get("/api/v1/audit-events?action=" + action).expectStatus().isOk())
            .get("content")
            .get(0);
    assertThat(entry.get("actorType").asString()).isEqualTo(actorType);
    assertThat(entry.get("actorId").asString()).isEqualTo(actor.toString());
  }

  private boolean isOffered(UUID at, UUID item) {
    return menuItem(at, item).get("available").asBoolean();
  }

  private boolean isChoiceOffered(UUID at, UUID choice) {
    return menuAt(at)
        .get("modifierGroups")
        .valueStream()
        .flatMap(group -> group.get("choices").valueStream())
        .filter(row -> id(row).equals(choice))
        .findFirst()
        .orElseThrow()
        .get("available")
        .asBoolean();
  }

  private JsonNode menuItem(UUID at, UUID item) {
    return menuAt(at)
        .get("categories")
        .valueStream()
        .flatMap(category -> category.get("items").valueStream())
        .filter(row -> id(row).equals(item))
        .findFirst()
        .orElse(null);
  }

  private JsonNode menuAt(UUID at) {
    return json(browser(tenant).get("/api/v1/locations/" + at + "/menu").expectStatus().isOk());
  }

  private static ResponseSpec markItem(
      ApiSession session, UUID at, UUID item, Map<String, Object> mark) {
    return put(session, "/api/v1/locations/%s/menu-items/%s/sold-out".formatted(at, item), mark);
  }

  private static ResponseSpec markChoice(
      ApiSession session, UUID at, UUID choice, Map<String, Object> mark) {
    return put(
        session, "/api/v1/locations/%s/modifier-choices/%s/sold-out".formatted(at, choice), mark);
  }

  private static ResponseSpec put(ApiSession session, String path, Map<String, Object> body) {
    return session.send(HttpMethod.PUT, path, body, headers -> {});
  }

  private static UUID id(JsonNode row) {
    return UUID.fromString(row.get("id").asString());
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

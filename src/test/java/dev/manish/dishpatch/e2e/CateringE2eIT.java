package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An owner turns catering on, chooses its limits and what is catered, and guests read both menus
 * over real HTTP (KAN-302).
 */
class CateringE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;

  @BeforeEach
  void signedInOwner() {
    tenant = newTenant();
    location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
  }

  @Test
  void owner_choosesWhatIsCatered_andGuestsReadBothMenus() {
    String mains = created("/api/v1/menu/categories", Map.of("name", "Mains"));
    String trays = created("/api/v1/menu/categories", Map.of("name", "Trays"));
    item(mains, "Dal");
    final String momo = item(mains, "Momo");
    item(trays, "Momo tray");
    ApiSession guest = browser(tenant);
    String cateringMenu = "/api/v1/locations/%s/catering-menu".formatted(location);

    // Off by default: nothing to order from.
    code(guest.get(cateringMenu), 404, "CATERING_NOT_OFFERED");
    assertThat(terms(guest).get("enabled").asBoolean()).isFalse();

    put("/api/v1/menu/categories/%s/catering".formatted(trays), Map.of("offeredFor", "CATERING"))
        .expectStatus()
        .isOk();
    JsonNode both =
        json(
            put(
                    "/api/v1/menu/items/%s/catering".formatted(momo),
                    Map.of("offeredFor", "BOTH", "minQuantity", 10, "maxQuantity", 200))
                .expectStatus()
                .isOk());
    assertThat(both.get("offeredFor").asString()).isEqualTo("BOTH");
    assertThat(both.get("cateringMinQuantity").asInt()).isEqualTo(10);
    put(
            "/api/v1/menu/items/%s/catering".formatted(momo),
            Map.of("minQuantity", 10, "maxQuantity", 9))
        .expectStatus()
        .isBadRequest();
    change(settings(Map.of()), 0).expectStatus().isOk();

    JsonNode everyday =
        json(guest.get("/api/v1/locations/%s/menu".formatted(location)).expectStatus().isOk());
    assertThat(names(everyday)).containsExactly("Dal", "Momo");
    JsonNode catering = json(guest.get(cateringMenu).expectStatus().isOk());
    assertThat(names(catering)).containsExactly("Momo", "Momo tray");
    assertThat(catering.at("/categories/0/items/0/minQuantity").asInt()).isEqualTo(10);
    assertThat(catering.at("/categories/0/items/0/maxQuantity").asInt()).isEqualTo(200);
    // A search is of the everyday menu, so the tray is not found.
    JsonNode found =
        json(
            guest
                .get("/api/v1/locations/%s/menu/items?q=momo".formatted(location))
                .expectStatus()
                .isOk());
    assertThat(found).hasSize(1);

    List<String> audited =
        JdbcClient.create(dataSource)
            .sql("select action from audit_events where tenant_id = :tenant and action like :like")
            .param("tenant", tenant.getId())
            .param("like", "%CATERING%")
            .query(String.class)
            .list();
    assertThat(audited)
        .containsExactlyInAnyOrder(
            "MENU_CATERING_CHANGED", "MENU_CATERING_CHANGED", "CATERING_SETTINGS_CHANGED");
  }

  @Test
  void owner_changesTheLimits_andGuestsReadTheOnesThatConcernThem() {
    JsonNode before = json(owner.get(settingsPath()).expectStatus().isOk());
    assertThat(before.get("enabled").asBoolean()).isFalse();
    assertThat(before.get("daysAhead").asInt()).isEqualTo(14);

    change(settings(Map.of("maxOrderAmount", "2500.00", "maxOrdersPerDay", 3)), 0)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"");

    // Catering is paid online, so guests are offered none until the location can take cards.
    ApiSession guest = browser(tenant);
    assertThat(terms(guest).get("enabled").asBoolean()).isFalse();
    assertThat(cateringTimes(guest)).isEmpty();
    assertThat(json(owner.get(settingsPath()).expectStatus().isOk()).get("enabled").asBoolean())
        .isTrue();
    stripeAccounts.connect(tenant, location, true);
    assertThat(cateringTimes(guest)).isNotEmpty();
    JsonNode shown = terms(guest);
    assertThat(shown.get("enabled").asBoolean()).isTrue();
    assertThat(shown.at("/hours/0/opensAt").asString()).isEqualTo("10:00:00");
    assertThat(shown.get("minNoticeDays").asInt()).isEqualTo(2);
    assertThat(shown.get("minOrderAmount").asString()).isEqualTo("100.00");
    assertThat(shown.get("maxOrderAmount").asString()).isEqualTo("2500.00");
    assertThat(shown.has("maxOrdersPerDay")).isFalse();

    // Changed since it was read, or not valid.
    change(settings(Map.of()), 0).expectStatus().isEqualTo(412);
    change(settings(Map.of("hours", List.of())), 1).expectStatus().isBadRequest();
    change(settings(Map.of("minNoticeDays", 30, "daysAhead", 20)), 1).expectStatus().isBadRequest();
    change(settings(Map.of("maxOrderAmount", "99.99")), 1).expectStatus().isBadRequest();

    browser(newTenant())
        .get("/api/v1/locations/%s/catering".formatted(location))
        .expectStatus()
        .isNotFound();
  }

  @Test
  void managerOfAnotherLocation_isRefused() {
    String email = newEmail();
    saveUser(tenant, email, Role.MANAGER);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);

    code(manager.get(settingsPath()), 403, "LOCATION_NOT_ASSIGNED");
  }

  private JsonNode cateringTimes(ApiSession guest) {
    return json(guest
            .get(
                "/api/v1/locations/%s/order-times?fulfillment=PICKUP&catering=true"
                    .formatted(location))
            .expectStatus()
            .isOk())
        .get("times");
  }

  private JsonNode terms(ApiSession guest) {
    return json(
        guest.get("/api/v1/locations/%s/catering".formatted(location)).expectStatus().isOk());
  }

  private String settingsPath() {
    return "/api/v1/admin/locations/%s/catering-settings".formatted(location);
  }

  private ResponseSpec change(Map<String, Object> settings, int version) {
    return owner.send(
        HttpMethod.PUT,
        settingsPath(),
        settings,
        headers -> headers.setIfMatch("\"%d\"".formatted(version)));
  }

  /** Catering on, Fridays 10:00 to 16:00, two days' notice and at least 100.00, with changes. */
  private static Map<String, Object> settings(Map<String, Object> changes) {
    Map<String, Object> settings =
        new HashMap<>(
            Map.of(
                "enabled",
                true,
                "hours",
                List.of(Map.of("day", "FRIDAY", "opensAt", "10:00:00", "closesAt", "16:00:00")),
                "minNoticeDays",
                2,
                "daysAhead",
                60,
                "preparationMinutes",
                180,
                "minOrderAmount",
                "100.00"));
    settings.putAll(changes);
    return settings;
  }

  /** Puts a menu choice with the version a new row has. */
  private ResponseSpec put(String path, Map<String, Object> body) {
    return owner.send(HttpMethod.PUT, path, body, headers -> headers.setIfMatch("\"0\""));
  }

  private String item(String category, String name) {
    return created(
        "/api/v1/menu/items", Map.of("categoryId", category, "name", name, "price", "9.00"));
  }

  private String created(String path, Map<String, Object> body) {
    return json(owner.post(path, body).expectStatus().isCreated()).get("id").asString();
  }

  private static List<String> names(JsonNode menu) {
    return menu.findValues("items").stream()
        .flatMap(items -> items.valueStream())
        .map(item -> item.get("name").asString())
        .toList();
  }

  private static void code(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

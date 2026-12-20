package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TwoTenants;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Owners and managers manage menu items over real HTTP (KAN-88): prices, availability, order, and a
 * location's own price for a shared item, with a manager kept to their own location (BR-007).
 */
class MenuItemE2eIT extends ApiE2eTest {

  private static final String ITEMS = "/api/v1/menu/items";

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @Test
  void owner_managesSharedItems_andSetsLocationPrice() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String category = created(owner, "/api/v1/menu/categories", Map.of("name", "Mains"));

    JsonNode dal =
        json(
            owner
                .post(
                    ITEMS,
                    Map.of(
                        "categoryId",
                        category,
                        "name",
                        "Dal",
                        "price",
                        9.5,
                        "tags",
                        List.of("vegan")))
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody());
    String momo =
        created(owner, ITEMS, Map.of("categoryId", category, "name", "Momo", "price", 12));
    String dalId = dal.get("id").asString();

    owner
        .send(
            HttpMethod.PATCH,
            ITEMS + "/" + dalId,
            Map.of("price", 10.25),
            headers -> {
              headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
              headers.setIfMatch("\"" + dal.get("version").asLong() + "\"");
            })
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.price")
        .isEqualTo(10.25);
    owner
        .send(
            HttpMethod.PUT,
            ITEMS + "/" + dalId + "/availability",
            Map.of(
                "availability",
                "SOLD_OUT",
                "soldOutUntil",
                Instant.now().plus(1, ChronoUnit.HOURS).toString()),
            anyVersion())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.availability")
        .isEqualTo("SOLD_OUT");
    owner
        .send(
            HttpMethod.PUT,
            ITEMS + "/order",
            Map.of("categoryId", category, "itemIds", List.of(momo, dalId)),
            headers -> {})
        .expectStatus()
        .isNoContent();
    owner
        .send(
            HttpMethod.PUT,
            ITEMS + "/" + dalId + "/locations/" + location,
            Map.of("price", 11),
            headers -> {})
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.price")
        .isEqualTo(11);

    owner
        .get(ITEMS + "?categoryId=" + category)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo("Momo")
        .jsonPath("$[1].tags[0]")
        .isEqualTo("vegan");
    owner
        .get(ITEMS + "/" + dalId + "/locations")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].locationId")
        .isEqualTo(location.toString());
    owner
        .send(
            HttpMethod.DELETE, ITEMS + "/" + dalId + "/locations/" + location, null, headers -> {})
        .expectStatus()
        .isNoContent();
  }

  @Test
  void manager_cannotAddSharedItems_andStaffCannotManageItems() {
    Tenant tenant = newTenant();
    ApiSession owner = signIn(tenant, Role.OWNER);
    String category = created(owner, "/api/v1/menu/categories", Map.of("name", "Mains"));
    ApiSession manager = signIn(tenant, Role.MANAGER);
    ApiSession staff = signIn(tenant, Role.STAFF);

    manager
        .post(ITEMS, Map.of("categoryId", category, "name", "Dal", "price", 9))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OWNERS_ONLY");
    staff.get(ITEMS + "?categoryId=" + category).expectStatus().isForbidden();
  }

  @Test
  void anotherRestaurant_cannotFindOrChangeTheMenu_andSeesNoneOfIt() {
    Tenant tenant = newTenant();
    final UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String category = created(owner, "/api/v1/menu/categories", Map.of("name", "Mains"));
    String dal = created(owner, ITEMS, Map.of("categoryId", category, "name", "Dal", "price", 9));
    Tenant otherTenant = newTenant();
    ApiSession otherOwner = signIn(otherTenant, Role.OWNER);

    otherOwner.get(ITEMS + "?categoryId=" + category).expectStatus().isNotFound();
    otherOwner.get(ITEMS + "/" + dal + "/locations").expectStatus().isNotFound();
    otherOwner
        .send(
            HttpMethod.PUT,
            ITEMS + "/" + dal + "/availability",
            Map.of("availability", "HIDDEN"),
            anyVersion())
        .expectStatus()
        .isNotFound();
    otherOwner
        .send(HttpMethod.POST, ITEMS + "/" + dal + "/archive", null, anyVersion())
        .expectStatus()
        .isNotFound();
    otherOwner
        .send(
            HttpMethod.POST, "/api/v1/menu/categories/" + category + "/archive", null, anyVersion())
        .expectStatus()
        .isNotFound();

    String theirView =
        new String(
            browser(otherTenant)
                .get("/api/v1/locations/" + location + "/menu")
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody(),
            StandardCharsets.UTF_8);
    assertThat(theirView).doesNotContain("Dal").doesNotContain("Mains");
    assertThat(
            json(owner
                    .get(ITEMS + "?categoryId=" + category)
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
                .get(0)
                .get("availability")
                .asString())
        .isEqualTo("AVAILABLE");
  }

  private ApiSession signIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static String created(ApiSession session, String path, Map<String, ?> body) {
    return json(session
            .post(path, body)
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody())
        .get("id")
        .asString();
  }

  private static JsonNode json(byte[] body) {
    return JsonMapper.shared().readTree(body);
  }

  private static Consumer<HttpHeaders> anyVersion() {
    return headers -> headers.set(HttpHeaders.IF_MATCH, "*");
  }

  private UUID saveLocation(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                locations
                    .save(
                        new Location(
                            "main",
                            "Main Street",
                            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                            "+12125550123",
                            ZoneId.of("America/New_York"),
                            Currency.getInstance("USD"),
                            "MS-"))
                    .getId()));
  }
}

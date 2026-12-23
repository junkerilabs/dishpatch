package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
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
 * Owners and managers organize menu categories over real HTTP (KAN-87): create, rename with
 * If-Match, archive, restore and reorder, and a manager kept to their own location (BR-007).
 */
class MenuCategoryE2eIT extends ApiE2eTest {

  private static final String CATEGORIES = "/api/v1/menu/categories";

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private TransactionTemplate transactions;

  @Test
  void owner_buildsTheSharedMenu_renamesArchivesRestoresAndReorders() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);

    JsonNode drinks = create(owner, Map.of("name", "Drinks"));
    JsonNode sides = create(owner, Map.of("name", "Sides", "description", "Small plates"));
    String drinksId = drinks.get("id").asString();
    String sidesId = sides.get("id").asString();

    owner
        .send(
            HttpMethod.PATCH,
            "%s/%s".formatted(CATEGORIES, drinksId),
            Map.of("name", "Cold drinks"),
            headers -> {
              headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
              headers.setIfMatch("\"%d\"".formatted(drinks.get("version").asLong()));
            })
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Cold drinks");
    owner
        .send(
            HttpMethod.PUT,
            CATEGORIES + "/order",
            Map.of("categoryIds", List.of(sidesId, drinksId)),
            headers -> {})
        .expectStatus()
        .isNoContent();
    owner
        .get(CATEGORIES)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo("Sides")
        .jsonPath("$[1].position")
        .isEqualTo(1);

    owner
        .send(HttpMethod.POST, "%s/%s/archive".formatted(CATEGORIES, sidesId), null, anyVersion())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.archived")
        .isEqualTo(true);
    owner
        .send(HttpMethod.POST, "%s/%s/archive".formatted(CATEGORIES, sidesId), null, ifMatch(sides))
        .expectStatus()
        .isEqualTo(412);
    owner
        .send(
            HttpMethod.POST,
            "%s/%s/restore".formatted(CATEGORIES, sidesId),
            null,
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.position")
        .isEqualTo(1);
    owner
        .send(
            HttpMethod.PUT,
            CATEGORIES + "/order",
            Map.of("categoryIds", List.of(sidesId)),
            headers -> {})
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("CATEGORY_ORDER_MISMATCH");
  }

  @Test
  void owner_atTheCategoryCap_isRefusedWithMenuLimitReached() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              for (int i = 0; i < 200; i++) {
                categories.save(MenuCategory.brandWide("Category " + i, "", i));
              }
              return null;
            }));

    owner
        .post(CATEGORIES, Map.of("name", "One too many"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("MENU_LIMIT_REACHED");
  }

  @Test
  void manager_organizesTheirLocation_butNotTheSharedMenu() {
    Tenant tenant = newTenant();
    final UUID location = saveLocation(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    UUID manager = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(location, manager),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    ApiSession signedInManager = browser(tenant);
    signedInManager.signIn(managerEmail, PASSWORD);

    create(signedInManager, Map.of("name", "Specials", "locationId", location.toString()));
    signedInManager
        .get("%s?locationId=%s".formatted(CATEGORIES, location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].locationId")
        .isEqualTo(location.toString());
    signedInManager.post(CATEGORIES, Map.of("name", "Drinks")).expectStatus().isForbidden();
  }

  @Test
  void staffMember_cannotOrganizeTheMenu() {
    Tenant tenant = newTenant();
    String staffEmail = newEmail();
    saveUser(tenant, staffEmail, Role.STAFF);
    ApiSession staff = browser(tenant);
    staff.signIn(staffEmail, PASSWORD);

    staff.get(CATEGORIES).expectStatus().isForbidden();
  }

  private static JsonNode create(ApiSession session, Map<String, String> body) {
    byte[] response =
        session
            .post(CATEGORIES, body)
            .expectStatus()
            .isCreated()
            .expectHeader()
            .exists(HttpHeaders.ETAG)
            .expectBody()
            .returnResult()
            .getResponseBody();
    return JsonMapper.shared().readTree(response);
  }

  /** The version the caller read first, which every later change has made stale. */
  private static Consumer<HttpHeaders> ifMatch(JsonNode category) {
    return headers -> headers.setIfMatch("\"%d\"".formatted(category.get("version").asLong()));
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

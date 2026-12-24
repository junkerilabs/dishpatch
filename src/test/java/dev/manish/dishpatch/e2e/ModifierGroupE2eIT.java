package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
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
 * Modifier groups over real HTTP (KAN-89): a group with choices and limits, a location's own
 * availability for a shared choice, an item offering the group, and the limits checked.
 */
class ModifierGroupE2eIT extends ApiE2eTest {

  private static final String GROUPS = "/api/v1/menu/modifier-groups";

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @Test
  void owner_buildsSpiceLevels_andOffersThemWithAnItem() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    JsonNode group =
        post(
            owner,
            GROUPS,
            Map.of(
                "name",
                "Spice level",
                "minChoices",
                1,
                "maxChoices",
                1,
                "choices",
                List.of(Map.of("name", "Mild"), Map.of("name", "Hot", "priceDelta", "0.50"))));
    String groupId = group.get("id").asString();
    String hot = group.get("choices").get(1).get("id").asString();

    owner
        .send(
            HttpMethod.PATCH,
            "%s/%s".formatted(GROUPS, groupId),
            Map.of("minChoices", 3),
            headers -> {
              headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
              headers.set(HttpHeaders.IF_MATCH, "*");
            })
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("MODIFIER_LIMITS_INVALID");
    owner
        .send(
            HttpMethod.POST,
            "%s/%s/choices".formatted(GROUPS, groupId),
            Map.of("name", "Very hot"),
            anyVersion())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.choices.length()")
        .isEqualTo(3);
    owner
        .send(
            HttpMethod.PUT,
            "%s/%s/choices/%s/locations/%s".formatted(GROUPS, groupId, hot, location),
            Map.of("available", false),
            headers -> {})
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.available")
        .isEqualTo(false);

    String category =
        post(owner, "/api/v1/menu/categories", Map.of("name", "Mains")).get("id").asString();
    String item =
        post(
                owner,
                "/api/v1/menu/items",
                Map.of("categoryId", category, "name", "Dal", "price", "9.00"))
            .get("id")
            .asString();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/modifier-groups".formatted(item),
            Map.of("groupIds", List.of(groupId)),
            anyVersion())
        .expectStatus()
        .isOk();
    owner.get(GROUPS).expectStatus().isOk().expectBody().jsonPath("$[0].maxChoices").isEqualTo(1);
  }

  @Test
  void owner_offersGroupsAgain_keepingSomeAndMovingThem() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String category =
        post(owner, "/api/v1/menu/categories", Map.of("name", "Mains")).get("id").asString();
    String item =
        post(
                owner,
                "/api/v1/menu/items",
                Map.of("categoryId", category, "name", "Dal", "price", "9.00"))
            .get("id")
            .asString();
    String spice = group(owner, "Spice");
    String sauce = group(owner, "Sauce");
    String side = group(owner, "Side");

    String first = offer(owner, item, "*", List.of(spice, sauce));
    String moved = offer(owner, item, first, List.of(sauce, spice));
    assertThat(moved).isNotEqualTo(first);
    offer(owner, item, moved, List.of(side, sauce));
    browser(tenant)
        .get("/api/v1/locations/%s/menu".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.categories[0].items[0].modifierGroupIds")
        .isEqualTo(List.of(side, sauce));
  }

  private static String group(ApiSession owner, String name) {
    return post(
            owner,
            GROUPS,
            Map.of("name", name, "minChoices", 0, "choices", List.of(Map.of("name", "One"))))
        .get("id")
        .asString();
  }

  private static String offer(
      ApiSession owner, String item, String version, List<String> groupIds) {
    return owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/modifier-groups".formatted(item),
            Map.of("groupIds", groupIds),
            headers -> headers.set(HttpHeaders.IF_MATCH, version))
        .expectStatus()
        .isOk()
        .returnResult(Void.class)
        .getResponseHeaders()
        .getETag();
  }

  @Test
  void aLocationsOwnGroup_hasNoPerLocationAvailabilityToList() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String groupId =
        post(
                owner,
                GROUPS,
                Map.of(
                    "locationId",
                    location.toString(),
                    "name",
                    "Sauce",
                    "minChoices",
                    0,
                    "choices",
                    List.of(Map.of("name", "Mint"))))
            .get("id")
            .asString();

    owner
        .get("%s/%s/locations".formatted(GROUPS, groupId))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("MODIFIER_GROUP_NOT_SHARED");
  }

  @Test
  void manager_cannotAddSharedGroups() {
    Tenant tenant = newTenant();
    ApiSession manager = signIn(tenant, Role.MANAGER);

    manager
        .post(GROUPS, Map.of("name", "Spice", "minChoices", 0, "choices", List.of()))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OWNERS_ONLY");
  }

  @Test
  void owner_isAskedForTheFewestChoices_whenTheBodyLeavesItOut() {
    Tenant tenant = newTenant();
    ApiSession owner = signIn(tenant, Role.OWNER);

    owner
        .post(GROUPS, Map.of("name", "Spice", "choices", List.of()))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
  }

  private ApiSession signIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static JsonNode post(ApiSession session, String path, Map<String, ?> body) {
    return JsonMapper.shared()
        .readTree(
            session
                .post(path, body)
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody());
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

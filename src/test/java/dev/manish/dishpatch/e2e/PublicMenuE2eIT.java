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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The storefront reads a location's menu over real HTTP without signing in (KAN-86): the location's
 * price, hidden items left out, a 304 for a menu the browser already has, a new version after any
 * change, and search by name or tag.
 */
class PublicMenuE2eIT extends ApiE2eTest {

  private static final String ITEMS = "/api/v1/menu/items";

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @Test
  void guests_readTheLocationsMenu_andRevalidateItByVersion() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String category = created(owner, "/api/v1/menu/categories", Map.of("name", "Mains"));
    String dal =
        created(
            owner,
            ITEMS,
            Map.of(
                "categoryId",
                category,
                "name",
                "Dal Makhani",
                "price",
                9.5,
                "tags",
                List.of("vegan")));
    String momo =
        created(owner, ITEMS, Map.of("categoryId", category, "name", "Momo", "price", 12));
    owner
        .send(
            HttpMethod.PUT,
            ITEMS + "/" + momo + "/availability",
            Map.of("availability", "HIDDEN"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    owner
        .send(
            HttpMethod.PUT,
            ITEMS + "/" + dal + "/locations/" + location,
            Map.of("price", 11),
            headers -> {})
        .expectStatus()
        .isOk();
    ApiSession guest = browser(tenant);
    String path = "/api/v1/locations/" + location + "/menu";

    var first = guest.get(path).expectStatus().isOk().expectBody().returnResult();
    String etag = first.getResponseHeaders().getETag();
    JsonNode menu = JsonMapper.shared().readTree(first.getResponseBody());
    assertThat(etag).isNotBlank();
    JsonNode items = menu.get("categories").get(0).get("items");
    assertThat(items).hasSize(1);
    assertThat(items.get(0).get("name").asString()).isEqualTo("Dal Makhani");
    assertThat(items.get(0).get("price").decimalValue()).isEqualByComparingTo("11");
    assertThat(items.get(0).get("availability").asString()).isEqualTo("AVAILABLE");

    guest
        .send(HttpMethod.GET, path, null, headers -> headers.setIfNoneMatch(etag))
        .expectStatus()
        .isNotModified();

    owner
        .send(
            HttpMethod.PUT,
            ITEMS + "/" + dal + "/locations/" + location,
            Map.of("price", 10),
            headers -> {})
        .expectStatus()
        .isOk();
    var second =
        guest
            .send(HttpMethod.GET, path, null, headers -> headers.setIfNoneMatch(etag))
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult();
    assertThat(second.getResponseHeaders().getETag()).isNotEqualTo(etag);
    assertThat(
            JsonMapper.shared()
                .readTree(second.getResponseBody())
                .get("categories")
                .get(0)
                .get("items")
                .get(0)
                .get("price")
                .decimalValue())
        .isEqualByComparingTo("10");
  }

  @Test
  void search_findsItemsByWordsInTheirNamesOrByTag() {
    Tenant tenant = newTenant();
    final UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String mains = created(owner, "/api/v1/menu/categories", Map.of("name", "Mains"));
    String drinks = created(owner, "/api/v1/menu/categories", Map.of("name", "Drinks"));
    created(
        owner,
        ITEMS,
        Map.of("categoryId", mains, "name", "Dal Makhani", "price", 9.5, "tags", List.of("vegan")));
    created(owner, ITEMS, Map.of("categoryId", mains, "name", "Chicken Momo", "price", 12));
    created(owner, ITEMS, Map.of("categoryId", drinks, "name", "Mango Lassi", "price", 4));
    ApiSession guest = browser(tenant);
    String path = "/api/v1/locations/" + location + "/menu?search=";

    assertThat(names(guest, path + "mak")).containsExactly("Dal Makhani");
    assertThat(names(guest, path + "mango lass")).containsExactly("Mango Lassi");
    assertThat(names(guest, path + "vegan")).containsExactly("Dal Makhani");
    assertThat(names(guest, path + "pizza")).isEmpty();
    assertThat(names(guest, path + "%21%26%7C")).isEmpty();
  }

  @Test
  void unknownLocation_isNotFound_andAnEmptyLocationHasAnEmptyMenu() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession guest = browser(tenant);

    guest
        .get("/api/v1/locations/" + UUID.randomUUID() + "/menu")
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
    guest
        .get("/api/v1/locations/" + UUID.randomUUID() + "/menu?search=dal")
        .expectStatus()
        .isNotFound();
    guest
        .get("/api/v1/locations/" + location + "/menu")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.categories")
        .isEmpty();
  }

  private static List<String> names(ApiSession guest, String path) {
    JsonNode menu =
        JsonMapper.shared()
            .readTree(
                guest
                    .get(path)
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    return menu.get("categories")
        .valueStream()
        .flatMap(category -> category.get("items").valueStream())
        .map(item -> item.get("name").asString())
        .toList();
  }

  private ApiSession signIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static String created(ApiSession session, String path, Map<String, ?> body) {
    return JsonMapper.shared()
        .readTree(
            session
                .post(path, body)
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody())
        .get("id")
        .asString();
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

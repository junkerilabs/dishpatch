package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * An owner builds a menu and sets one location's price, and a shopper reads that location's menu,
 * revalidates it with its {@code ETag} and searches it, over real HTTP (KAN-86).
 */
class PublicMenuE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;

  @Test
  void shopper_readsTheLocationsMenu_revalidatesIt_andSearchesIt() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession shopper = browser(tenant);
    UUID location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String menu = "/api/v1/locations/%s/menu".formatted(location);
    String category = id(owner.post("/api/v1/menu/categories", Map.of("name", "Mains")));
    String item =
        id(
            owner.post(
                "/api/v1/menu/items",
                Map.of(
                    "categoryId",
                    category,
                    "name",
                    "Chicken momo",
                    "price",
                    "9.00",
                    "tags",
                    List.of("dumplings"))));
    setPriceAt(owner, item, location, "9.50");

    String etag =
        shopper
            .get(menu)
            .expectStatus()
            .isOk()
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "no-cache, public")
            .expectBody()
            .jsonPath("$.categories[0].name")
            .isEqualTo("Mains")
            .jsonPath("$.categories[0].items[0].price")
            .isEqualTo("9.50")
            .jsonPath("$.categories[0].items[0].available")
            .isEqualTo(true)
            .returnResult()
            .getResponseHeaders()
            .getETag();
    assertThat(etag).isNotBlank();

    shopper
        .send(HttpMethod.GET, menu, null, headers -> headers.setIfNoneMatch(etag))
        .expectStatus()
        .isNotModified();

    setPriceAt(owner, item, location, "10.00");
    shopper
        .send(HttpMethod.GET, menu, null, headers -> headers.setIfNoneMatch(etag))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.categories[0].items[0].price")
        .isEqualTo("10.00");

    shopper
        .get("%s/items?q=dumpl".formatted(menu))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo("Chicken momo")
        .jsonPath("$[0].price")
        .isEqualTo("10.00");
  }

  @Test
  void shopper_getsNotFound_forAnUnknownOrArchivedLocation() {
    Tenant tenant = newTenant();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID archived = TestLocations.insert(jdbc, tenant.getId());
    TestLocations.archive(jdbc, archived);
    ApiSession shopper = browser(tenant);

    for (UUID missing : List.of(archived, UUID.randomUUID())) {
      shopper
          .get("/api/v1/locations/%s/menu".formatted(missing))
          .expectStatus()
          .isNotFound()
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("NOT_FOUND");
    }
  }

  private static void setPriceAt(ApiSession owner, String item, UUID location, String price) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/menu/items/%s/locations/%s".formatted(item, location),
            Map.of("price", price),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private static String id(ResponseSpec response) {
    return JsonMapper.shared()
        .readTree(response.expectStatus().isCreated().expectBody().returnResult().getResponseBody())
        .get("id")
        .asString();
  }
}

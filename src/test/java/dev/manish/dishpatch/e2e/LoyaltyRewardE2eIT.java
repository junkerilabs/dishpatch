package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.json.JsonMapper;

/**
 * An owner adds a free-item reward for a menu item, changes, archives and restores it while a
 * manager reads the catalog, over real HTTP (KAN-129).
 */
class LoyaltyRewardE2eIT extends ApiE2eTest {

  private static final String REWARDS = "/api/v1/loyalty/rewards";

  @Test
  void owner_managesRewards_andManagerReadsThem() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    String category = created(owner, "/api/v1/menu/categories", Map.of("name", TestData.title()));
    String item =
        created(
            owner,
            "/api/v1/menu/items",
            Map.of("categoryId", category, "name", TestData.title(), "price", "9.50"));

    String reward = created(owner, REWARDS, freeItem(item, TestData.title(), 300));

    manager
        .get(REWARDS + "?status=ACTIVE&type=FREE_ITEM")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].id")
        .isEqualTo(reward)
        .jsonPath("$.content[0].menuItemId")
        .isEqualTo(item);
    owner
        .send(
            HttpMethod.PUT,
            "%s/%s".formatted(REWARDS, reward),
            freeItem(item, TestData.title(), 250),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.pointsCost")
        .isEqualTo(250);
    manager
        .send(
            HttpMethod.DELETE,
            "%s/%s".formatted(REWARDS, reward),
            null,
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isForbidden();
    owner
        .send(
            HttpMethod.DELETE,
            "%s/%s".formatted(REWARDS, reward),
            null,
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isNoContent();
    manager
        .get("%s/%s".formatted(REWARDS, reward))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("ARCHIVED");

    owner
        .send(
            HttpMethod.POST,
            "%s/%s/restore".formatted(REWARDS, reward),
            null,
            headers -> headers.setIfMatch("\"2\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("PAUSED");
  }

  private static Map<String, Object> freeItem(String item, String name, int cost) {
    return Map.of(
        "name",
        name,
        "type",
        "FREE_ITEM",
        "pointsCost",
        cost,
        "menuItemId",
        item,
        "locationIds",
        List.of(),
        "active",
        true,
        "displayOrder",
        0);
  }

  private static String created(ApiSession session, String path, Map<String, ?> body) {
    byte[] response =
        session
            .post(path, body)
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody();
    assertThat(response).isNotNull();
    return JsonMapper.shared().readTree(response).get("id").asString();
  }
}

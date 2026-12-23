package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An owner adds tiers, moves a threshold and archives a tier while a manager reads them, over real
 * HTTP (KAN-130). A tier a reward names as its minimum cannot be archived (KAN-263).
 */
class LoyaltyTierE2eIT extends ApiE2eTest {

  private static final String TIERS = "/api/v1/loyalty/tiers";

  @Test
  void owner_managesTiers_andManagerReadsThem() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);

    String silver = create(owner, TestData.title(), 100);
    String goldName = TestData.title();
    String gold = create(owner, goldName, 500);

    owner
        .send(
            HttpMethod.PUT,
            TIERS + "/" + gold,
            tier(goldName, 50),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"");
    manager
        .get(TIERS)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].id")
        .isEqualTo(gold)
        .jsonPath("$.content[1].id")
        .isEqualTo(silver);

    manager
        .get(TIERS + "/" + silver)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"");
    manager
        .send(HttpMethod.DELETE, TIERS + "/" + silver, null, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isForbidden();
    // A reward gated by Gold keeps Gold from being archived under it (KAN-263).
    owner
        .post(
            "/api/v1/loyalty/rewards",
            Map.of(
                "name",
                TestData.title(),
                "type",
                "AMOUNT_OFF",
                "pointsCost",
                100,
                "amountOff",
                "5.00",
                "locationIds",
                java.util.List.of(),
                "active",
                true,
                "displayOrder",
                0,
                "minTierId",
                gold))
        .expectStatus()
        .isCreated();
    owner
        .send(HttpMethod.DELETE, TIERS + "/" + gold, null, headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_TIER_IN_USE");
    // Switching Gold off would open the reward to everyone just the same.
    owner
        .send(
            HttpMethod.PUT,
            TIERS + "/" + gold,
            Map.of("name", goldName, "minPoints", 50, "earnMultiplier", "1.25", "active", false),
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_TIER_IN_USE");
    owner
        .send(HttpMethod.DELETE, TIERS + "/" + silver, null, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isNoContent();

    manager
        .get(TIERS)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1);
    manager
        .get(TIERS + "/" + silver)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.archivedAt")
        .exists();
  }

  @Test
  void tiersThatAreOff_cannotBeRewardMinimums() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String name = TestData.title();
    String bronze = create(owner, name, 10);
    owner
        .send(
            HttpMethod.PUT,
            TIERS + "/" + bronze,
            Map.of("name", name, "minPoints", 10, "earnMultiplier", "1.25", "active", false),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();

    // No member can reach a tier that is off, so a reward gated on it would match nobody.
    owner
        .post(
            "/api/v1/loyalty/rewards",
            Map.of(
                "name",
                TestData.title(),
                "type",
                "AMOUNT_OFF",
                "pointsCost",
                100,
                "amountOff",
                "5.00",
                "locationIds",
                java.util.List.of(),
                "active",
                true,
                "displayOrder",
                0,
                "minTierId",
                bronze))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_TIER_UNKNOWN");
  }

  private static String create(ApiSession owner, String name, int minPoints) {
    byte[] body =
        owner
            .post(TIERS, tier(name, minPoints))
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody();
    assertThat(body).isNotNull();
    JsonNode created = JsonMapper.shared().readTree(body);
    return created.get("id").asString();
  }

  private static Map<String, Object> tier(String name, int minPoints) {
    return Map.of("name", name, "minPoints", minPoints, "earnMultiplier", "1.25", "active", true);
  }
}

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
 * An owner runs a double-points weekend campaign, changes, archives and restores it while a manager
 * reads the campaigns, over real HTTP (KAN-131).
 */
class LoyaltyCampaignE2eIT extends ApiE2eTest {

  private static final String CAMPAIGNS = "/api/v1/loyalty/campaigns";

  @Test
  void owner_managesCampaigns_andManagerReadsThem() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);

    byte[] body =
        owner
            .post(CAMPAIGNS, multiplier(TestData.title(), "2.00"))
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody();
    assertThat(body).isNotNull();
    String campaign = JsonMapper.shared().readTree(body).get("id").asString();

    manager
        .get(CAMPAIGNS + "?status=ACTIVE&type=MULTIPLIER")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].id")
        .isEqualTo(campaign)
        .jsonPath("$.content[0].daysOfWeek[0]")
        .isEqualTo("SATURDAY");
    owner
        .send(
            HttpMethod.PUT,
            "%s/%s".formatted(CAMPAIGNS, campaign),
            multiplier(TestData.title(), "3.00"),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.multiplier")
        .isEqualTo("3.00");
    manager
        .send(
            HttpMethod.DELETE,
            "%s/%s".formatted(CAMPAIGNS, campaign),
            null,
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isForbidden();
    owner
        .send(
            HttpMethod.DELETE,
            "%s/%s".formatted(CAMPAIGNS, campaign),
            null,
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isNoContent();
    manager
        .get("%s/%s".formatted(CAMPAIGNS, campaign))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("ARCHIVED");

    owner
        .send(
            HttpMethod.POST,
            "%s/%s/restore".formatted(CAMPAIGNS, campaign),
            null,
            headers -> headers.setIfMatch("\"2\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("PAUSED");
  }

  private static Map<String, Object> multiplier(String name, String multiplier) {
    return Map.of(
        "name",
        name,
        "type",
        "MULTIPLIER",
        "multiplier",
        multiplier,
        "menuItemIds",
        List.of(),
        "locationIds",
        List.of(),
        "daysOfWeek",
        List.of("SUNDAY", "SATURDAY"),
        "active",
        true);
  }
}

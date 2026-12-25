package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Over real HTTP (KAN-127, KAN-261): a customer joins, a manager finds them in the member list,
 * reads their page, gives them points and reads their history, and an owner puts them in a tier and
 * clears it. A manager's adjustment over their limit waits for an owner, who approves it, and
 * nobody adjusts their own points.
 */
class LoyaltyMemberAdminE2eIT extends ApiE2eTest {

  private static final String LOYALTY = "/api/v1/loyalty";
  private static final String MEMBERS = LOYALTY + "/members";

  @Test
  void managerAdjustsPoints_andOwnerSetsAndClearsTier() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    String customerEmail = newEmail();
    final UUID customerId = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    ApiSession customer = browser(tenant);
    customer.signIn(customerEmail, PASSWORD);

    owner
        .send(HttpMethod.PUT, LOYALTY + "/settings", settings(), h -> h.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    String tier = id(owner, LOYALTY + "/tiers", tier());
    customer.post(LOYALTY + "/me/join", null).expectStatus().isOk();
    String member = "%s/%s".formatted(MEMBERS, customerId);

    manager
        .get("%s?search=%s".formatted(MEMBERS, customerEmail))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.members[0].userId")
        .isEqualTo(customerId.toString())
        .jsonPath("$.members[0].balance")
        .isEqualTo(0)
        .jsonPath("$.members[0].pointsOwed")
        .isEqualTo(0);
    // The list masks the email, so part of one finds nobody.
    manager
        .get("%s?search=%s".formatted(MEMBERS, customerEmail.substring(1)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.members")
        .isEmpty();
    byte[] adjusted =
        manager
            .post(
                "%s/adjustments".formatted(member),
                Map.of("points", 200, "reason", "Sorry for the wait"))
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.balanceAfter")
            .isEqualTo(200)
            .returnResult()
            .getResponseBody();
    // Neither the adjustment's answer nor the member page, nested parts included, shows a manager
    // the member's full email (KAN-262).
    assertThat(text(adjusted)).doesNotContain(customerEmail);
    assertThat(text(manager.get(member).expectStatus().isOk().expectBody().returnResult()))
        .doesNotContain(customerEmail);
    manager
        .get("%s/transactions".formatted(member))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.transactions[0].type")
        .isEqualTo("ADJUSTMENT")
        .jsonPath("$.transactions[0].reason")
        .isEqualTo("Sorry for the wait");
    String etag = etag(manager, member);

    manager
        .send(
            HttpMethod.PUT,
            "%s/tier-override".formatted(member),
            Map.of("tierId", tier, "note", "VIP guest"),
            h -> h.setIfMatch(etag))
        .expectStatus()
        .isForbidden();
    owner
        .send(
            HttpMethod.PUT,
            "%s/tier-override".formatted(member),
            Map.of("tierId", tier, "note", "VIP guest"),
            h -> h.setIfMatch(etag))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.standing.tier.id")
        .isEqualTo(tier)
        .jsonPath("$.tierOverride.inForce")
        .isEqualTo(true);
    owner
        .send(
            HttpMethod.DELETE,
            "%s/tier-override".formatted(member),
            null,
            h -> h.setIfMatch(etag(owner, member)))
        .expectStatus()
        .isNoContent();
    manager
        .get(member)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.tierChanges[0].reason")
        .isEqualTo("OVERRIDE_CLEARED")
        .jsonPath("$.standing.balance")
        .isEqualTo(200)
        .jsonPath("$.standing.pointsOwed")
        .isEqualTo(0);
  }

  @Test
  void managerAdjustmentOverTheLimit_waitsForAnOwner_andNobodyAdjustsTheirOwnPoints() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    final UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    String customerEmail = newEmail();
    final UUID customerId = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    owner
        .send(HttpMethod.PUT, LOYALTY + "/settings", settings(), h -> h.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    String member = "%s/%s".formatted(MEMBERS, customerId);

    manager
        .post(
            "%s/%s/adjustments".formatted(MEMBERS, managerId), Map.of("points", 5, "reason", "Me"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_ADJUSTMENT_SELF");
    byte[] waiting =
        manager
            .post(
                "%s/adjustments".formatted(member), Map.of("points", 800, "reason", "Big apology"))
            .expectStatus()
            .isAccepted()
            .expectBody()
            .returnResult()
            .getResponseBody();
    // No address at all, the customer's or anyone else's.
    assertThat(text(waiting)).doesNotContain("@");
    final String request = JsonMapper.shared().readTree(waiting).get("id").asString();
    owner
        .get(LOYALTY + "/pending-adjustments")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].id")
        .isEqualTo(request)
        .jsonPath("$[0].why")
        .isEqualTo("OVER_ONE_ADJUSTMENT");
    owner
        .post("%s/pending-adjustments/%s/approve".formatted(LOYALTY, request), null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("APPROVED");
    manager
        .get(member)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.standing.balance")
        .isEqualTo(800);
  }

  private static String etag(ApiSession session, String member) {
    String etag =
        session
            .get(member)
            .expectStatus()
            .isOk()
            .returnResult()
            .getResponseHeaders()
            .getFirst(HttpHeaders.ETAG);
    assertThat(etag).isNotNull();
    return etag;
  }

  private static Map<String, Object> settings() {
    return Map.ofEntries(
        Map.entry("enabled", true),
        Map.entry("pointsPerDollar", "1.00"),
        Map.entry("pointsDiscountEnabled", true),
        Map.entry("redeemPoints", 100),
        Map.entry("redeemValue", "5.00"),
        Map.entry("minRedeemPoints", 100),
        Map.entry("maxRedeemPercent", 50),
        Map.entry("signupBonus", 0),
        Map.entry("tiersEnabled", true),
        Map.entry("tierWindowMonths", 12),
        Map.entry("expiryEnabled", false),
        Map.entry("expiryMonths", 12),
        Map.entry("locationIds", List.of()));
  }

  private static Map<String, Object> tier() {
    return Map.of(
        "name", TestData.title(), "minPoints", 1000, "earnMultiplier", "2.00", "active", true);
  }

  private static String id(ApiSession session, String path, Map<String, ?> body) {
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

  /** A response body as text, for checks on everything it holds. */
  private static String text(byte[] body) {
    assertThat(body).isNotNull();
    return new String(body, StandardCharsets.UTF_8);
  }

  private static String text(EntityExchangeResult<byte[]> result) {
    return text(result.getResponseBody());
  }
}

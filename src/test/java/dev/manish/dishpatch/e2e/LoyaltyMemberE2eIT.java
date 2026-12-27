package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Source;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Type;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.json.JsonMapper;

/**
 * Over real HTTP (KAN-122, KAN-125): an owner turns the program on and adds a reward, a visitor
 * reads the public program, and a customer reads their account, joins, sees their points history
 * and the rewards they have unlocked, and leaves.
 */
class LoyaltyMemberE2eIT extends ApiE2eTest {

  private static final String LOYALTY = "/api/v1/loyalty";

  @Autowired private LoyaltyLedger ledger;

  @Test
  void visitorReadsTheProgram_andCustomerJoinsEarnsAndLeaves() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String customerEmail = newEmail();
    final UUID customerId = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession customer = browser(tenant);
    customer.signIn(customerEmail, PASSWORD);

    owner
        .send(HttpMethod.PUT, LOYALTY + "/settings", settings(), h -> h.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    String reward = created(owner, LOYALTY + "/rewards", reward());

    browser(tenant)
        .get(LOYALTY + "/program")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true)
        .jsonPath("$.rewards[0].id")
        .isEqualTo(reward);

    customer
        .get(LOYALTY + "/me")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("NOT_JOINED");
    customer
        .post(LOYALTY + "/me/join", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("JOINED");

    // Orders earn points in a later story; the ledger stands in for an order here.
    TwoTenants.as(
        tenant,
        () ->
            ledger.post(
                LedgerPosting.of(
                    ledger.memberFor(customerId).getId(),
                    Type.EARN,
                    150,
                    Source.ORDER,
                    UUID.randomUUID())));

    customer
        .get(LOYALTY + "/me")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.balance")
        .isEqualTo(150)
        .jsonPath("$.balanceValue")
        .isEqualTo("5.00");
    customer
        .get(LOYALTY + "/me/transactions")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.transactions[0].type")
        .isEqualTo("EARN")
        .jsonPath("$.transactions[0].points")
        .isEqualTo(150);
    customer
        .get(LOYALTY + "/me/rewards")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.rewards[0].id")
        .isEqualTo(reward)
        .jsonPath("$.rewards[0].unlocked")
        .isEqualTo(true);
    customer
        .send(
            HttpMethod.PUT,
            "%s/me/birthday".formatted(LOYALTY),
            Map.of("month", 7, "day", 14),
            headers -> {})
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.birthMonth")
        .isEqualTo(7)
        .jsonPath("$.birthDay")
        .isEqualTo(14);
    customer
        .post(LOYALTY + "/me/leave", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("LEFT")
        .jsonPath("$.balance")
        .isEqualTo(150)
        .jsonPath("$.pointsOwed")
        .isEqualTo(0);
    owner.get(LOYALTY + "/me").expectStatus().isForbidden();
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
        Map.entry("tiersEnabled", false),
        Map.entry("tierWindowMonths", 12),
        Map.entry("expiryEnabled", false),
        Map.entry("expiryMonths", 12),
        Map.entry("locationIds", List.of()));
  }

  private static Map<String, Object> reward() {
    return Map.of(
        "name",
        TestData.title(),
        "type",
        "AMOUNT_OFF",
        "pointsCost",
        100,
        "amountOff",
        "5.00",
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

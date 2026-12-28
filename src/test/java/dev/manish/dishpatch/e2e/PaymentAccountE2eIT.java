package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Setting a location up for card payments through Stripe Connect over real HTTP (KAN-214), with
 * Stripe's API stubbed: the owner gets a fresh onboarding link each time for one connected account,
 * the account's status always comes from Stripe, and only the owner, or an operator administrator
 * inside the restaurant (KAN-409), may start it.
 */
class PaymentAccountE2eIT extends ApiE2eTest {

  private static final String ONBOARDING_URL = "https://connect.stripe.com/setup/e/e2e";

  @Autowired private WireMockServer stripeApi;
  @Autowired private DataSource dataSource;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private TenantDomainRepository tenantDomains;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void owner_startsOnboarding_twice_forOneAccount_thenReadsStripesStatus() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    String accountId = TestData.secret("acct_", 16);
    stubOnboarding(accountId);
    String host = "order-%s.pasta.example".formatted(TestData.hex(8));
    tenantDomains.save(new TenantDomain(tenant, host));
    String email = newEmail();
    final UUID ownerId = saveUser(tenant, email, Role.OWNER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);

    owner
        .get(accountPath(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.state")
        .isEqualTo("NOT_STARTED")
        .jsonPath("$.accountId")
        .doesNotExist();
    for (int ask = 0; ask < 2; ask++) {
      owner
          .post(onboardingPath(location), null)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.url")
          .isEqualTo(ONBOARDING_URL)
          .jsonPath("$.expiresAt")
          .exists();
    }

    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v2/core/accounts"))
            .withHeader(
                "Idempotency-Key", equalTo("location-%s-connect-account".formatted(location)))
            .withRequestBody(matchingJsonPath("$.dashboard", equalTo("full")))
            .withRequestBody(
                matchingJsonPath(
                    "$.defaults.responsibilities.losses_collector", equalTo("stripe"))));
    // The storefront's host is registered on the new account once, so wallets show at checkout.
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_method_domains"))
            .withHeader("Stripe-Account", equalTo(accountId))
            .withRequestBody(containing("domain_name=%s".formatted(host))));
    stripeApi.verify(
        2,
        postRequestedFor(urlPathEqualTo("/v2/core/account_links"))
            .withRequestBody(matchingJsonPath("$.account", equalTo(accountId)))
            .withRequestBody(
                matchingJsonPath(
                    "$.use_case.account_onboarding.return_url",
                    equalTo(
                        "http://localhost:5173/settings/payments?location=%s"
                            .formatted(location)))));

    // The audit log names the owner who started it (KAN-278).
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select actor_id from audit_events
                     where tenant_id = :tenant and action = 'PAYMENT_ACCOUNT_CREATED'
                    """)
                .param("tenant", tenant.getId())
                .query(UUID.class)
                .list())
        .containsExactly(ownerId);

    // Right after the first link, the owner has not submitted anything yet.
    stubAccount(accountId, false, false, "[\"business_profile.url\"]");
    owner
        .get(accountPath(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.state")
        .isEqualTo("ONBOARDING")
        .jsonPath("$.detailsSubmitted")
        .isEqualTo(false);

    // Coming back from onboarding proves nothing; Stripe still needs the bank account.
    stubAccount(accountId, false, true, "[\"external_account\"]");
    owner
        .get(accountPath(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.state")
        .isEqualTo("RESTRICTED")
        .jsonPath("$.accountId")
        .isEqualTo(accountId)
        .jsonPath("$.chargesEnabled")
        .isEqualTo(false)
        .jsonPath("$.detailsSubmitted")
        .isEqualTo(true)
        .jsonPath("$.requirementsDue[0]")
        .isEqualTo("external_account");

    stubAccount(accountId, true, true, "[]");
    owner
        .get(accountPath(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.state")
        .isEqualTo("ACTIVE")
        .jsonPath("$.chargesEnabled")
        .isEqualTo(true)
        .jsonPath("$.requirementsDue")
        .isEmpty();
    stripeApi.verify(3, getRequestedFor(urlPathEqualTo("/v1/accounts/%s".formatted(accountId))));
  }

  @Test
  void manager_isRefused_andNoAccountIsCreated() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    stubOnboarding(TestData.secret("acct_", 16));
    String email = newEmail();
    saveUser(tenant, email, Role.MANAGER);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);

    manager.post(onboardingPath(location), null).expectStatus().isForbidden();
    manager.get(accountPath(location)).expectStatus().isForbidden();

    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/v2/core/accounts")));
  }

  @Test
  void signedOutCaller_isRefused() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    ApiSession stranger = browser(tenant);

    stranger.post(onboardingPath(location), null).expectStatus().isUnauthorized();
    stranger.get(accountPath(location)).expectStatus().isUnauthorized();

    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/v2/core/accounts")));
  }

  @Test
  void anotherRestaurantsLocation_isNotFound() {
    Tenant mine = newTenant();
    UUID theirs = stripeAccounts.saveUnconnectedLocation(newTenant());
    String email = newEmail();
    saveUser(mine, email, Role.OWNER);
    ApiSession owner = browser(mine);
    owner.signIn(email, PASSWORD);

    owner.post(onboardingPath(theirs), null).expectStatus().isNotFound();
    owner.get(accountPath(theirs)).expectStatus().isNotFound();

    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/v2/core/accounts")));
  }

  private void stubOnboarding(String accountId) {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_method_domains"))
            .willReturn(json("{\"id\":\"pmd_e2e\",\"object\":\"payment_method_domain\"}")));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v2/core/accounts"))
            .willReturn(
                json("{\"id\":\"%s\",\"object\":\"v2.core.account\"}".formatted(accountId))));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v2/core/account_links"))
            .willReturn(
                json(
                    """
                    {"object":"v2.core.account_link","account":"%s","url":"%s",\
                    "expires_at":"2030-01-01T00:00:00.000Z"}\
                    """
                        .formatted(accountId, ONBOARDING_URL))));
  }

  @Test
  void administrator_startsOnboardingInsideTheRestaurant_andTheOwnerReadsWhoAndWhy() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    stubOnboarding(TestData.secret("acct_", 16));
    ApiSession administrator = inside(tenant, OperatorRole.ADMIN);

    administrator
        .send(
            HttpMethod.POST,
            onboardingPath(location),
            null,
            headers -> headers.set("X-Operator-Reason", "Asked"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.url")
        .isEqualTo(ONBOARDING_URL);

    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    owner
        .get("/api/v1/audit-events?action=PAYMENT_ONBOARDING_STARTED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].actorType")
        .isEqualTo("OPERATOR");
    owner
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_CHANGED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].operatorName")
        .isNotEmpty()
        .jsonPath("$.content[0].targetId")
        .isEqualTo("POST %s".formatted(onboardingPath(location)))
        .jsonPath("$.content[0].note")
        .isEqualTo("Asked");
  }

  private void stubAccount(String accountId, boolean charges, boolean submitted, String due) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/accounts/%s".formatted(accountId)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"account","charges_enabled":%s,\
                    "payouts_enabled":%s,"details_submitted":%s,\
                    "requirements":{"past_due":[],"currently_due":%s}}\
                    """
                        .formatted(accountId, charges, charges, submitted, due))));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static String onboardingPath(UUID location) {
    return "/api/v1/admin/locations/%s/payments/onboarding".formatted(location);
  }

  private static String accountPath(UUID location) {
    return "/api/v1/admin/locations/%s/payments/account".formatted(location);
  }
}

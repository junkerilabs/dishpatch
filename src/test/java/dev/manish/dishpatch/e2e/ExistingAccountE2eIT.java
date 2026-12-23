package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Connecting a restaurant's existing Stripe account through Stripe's OAuth over real HTTP
 * (KAN-220), with Stripe stubbed: the owner gets Stripe's page with a single-use state, and coming
 * back with it and a code connects the account once. A forged, reused or declined answer changes
 * nothing, and only the owner may do either.
 */
class ExistingAccountE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void owner_connectsTheirExistingAccount_once() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    String accountId = "acct_%s".formatted(TestData.hex(16));
    stubConnection(accountId);
    ApiSession owner = signedIn(tenant, Role.OWNER);

    String state = start(owner, location);
    owner
        .post(completePath(location), Map.of("state", state, "code", "ac_e2e"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.state")
        .isEqualTo("ACTIVE")
        .jsonPath("$.accountId")
        .isEqualTo(accountId);
    owner
        .post(completePath(location), Map.of("state", state, "code", "ac_e2e"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_CONNECT_REFUSED");
    owner.post(startPath(location), null).expectStatus().isEqualTo(409);

    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/oauth/token"))
            .withRequestBody(containing("code=ac_e2e")));
    assertThat(accounts(location)).isOne();
  }

  @Test
  void forgedAndDeclinedAnswers_changeNothing() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    stubConnection("acct_%s".formatted(TestData.hex(16)));
    ApiSession owner = signedIn(tenant, Role.OWNER);

    start(owner, location);
    refused(owner, location, Map.of("state", TestData.secret("", 43), "code", "ac_e2e"));
    String state = start(owner, location);
    refused(owner, location, Map.of("state", state, "error", "access_denied"));
    owner.post(completePath(location), Map.of("code", "ac_e2e")).expectStatus().isBadRequest();

    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/oauth/token")));
    assertThat(accounts(location)).isZero();
  }

  @Test
  void anotherOwnersState_isRefused() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    stubConnection("acct_%s".formatted(TestData.hex(16)));
    String state = start(signedIn(tenant, Role.OWNER), location);

    refused(signedIn(tenant, Role.OWNER), location, Map.of("state", state, "code", "ac_e2e"));

    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/oauth/token")));
  }

  @Test
  void managersAndSignedOutCallers_areRefused() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveUnconnectedLocation(tenant);
    ApiSession manager = signedIn(tenant, Role.MANAGER);
    ApiSession stranger = browser(tenant);

    manager.post(startPath(location), null).expectStatus().isForbidden();
    manager
        .post(completePath(location), Map.of("state", "x", "code", "y"))
        .expectStatus()
        .isForbidden();
    stranger.post(startPath(location), null).expectStatus().isUnauthorized();
    stranger
        .post(completePath(location), Map.of("state", "x", "code", "y"))
        .expectStatus()
        .isUnauthorized();
  }

  private String start(ApiSession owner, UUID location) {
    byte[] body =
        owner
            .post(startPath(location), null)
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.expiresAt")
            .exists()
            .returnResult()
            .getResponseBodyContent();
    URI page = URI.create(JsonMapper.shared().readTree(body).get("url").asString());
    assertThat(page.getHost()).isEqualTo("connect.stripe.com");
    MultiValueMap<String, String> query =
        UriComponentsBuilder.fromUri(page).build().getQueryParams();
    assertThat(query.getFirst("scope")).isEqualTo("read_write");
    return query.getFirst("state");
  }

  private void refused(ApiSession owner, UUID location, Map<String, String> body) {
    owner
        .post(completePath(location), body)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_CONNECT_REFUSED");
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private int accounts(UUID location) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from payment_accounts where location_id = ?")
        .param(location)
        .query(Integer.class)
        .single();
  }

  private void stubConnection(String accountId) {
    stripeApi.stubFor(
        post(urlPathEqualTo("/oauth/token"))
            .willReturn(
                json(
                    """
                    {"access_token":"sk_test_never_kept","livemode":false,\
                    "scope":"read_write","stripe_user_id":"%s","token_type":"bearer"}\
                    """
                        .formatted(accountId))));
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/accounts/%s".formatted(accountId)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"account","charges_enabled":true,\
                    "payouts_enabled":true,"details_submitted":true,\
                    "requirements":{"past_due":[],"currently_due":[]}}\
                    """
                        .formatted(accountId))));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static String startPath(UUID location) {
    return "/api/v1/admin/locations/%s/payments/connect-existing".formatted(location);
  }

  private static String completePath(UUID location) {
    return "/api/v1/admin/locations/%s/payments/connect-existing/complete".formatted(location);
  }
}

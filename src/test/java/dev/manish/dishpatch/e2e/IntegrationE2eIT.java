package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * An owner connects, tests, turns on and disconnects a location's Stripe account over real HTTP
 * (KAN-145), with Stripe's API stubbed: secrets go in but only come back masked, a test asks
 * Stripe, every change is in the audit log, and nobody but the owner gets in.
 */
class IntegrationE2eIT extends ApiE2eTest {

  /** Made up, and long enough that its last four characters are shown. */
  private static final String SECRET_KEY = "not-a-real-stripe-key-ends-9876";

  @Autowired private WireMockServer stripeApi;
  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void owner_connectsTestsAndDisconnectsStripe_andSecretsOnlyComeBackMasked() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signIn(tenant, Role.OWNER);
    String path = "/api/v1/locations/" + location + "/integrations";

    owner
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].provider")
        .isEqualTo("STRIPE")
        .jsonPath("$[0].connected")
        .isEqualTo(false)
        .jsonPath("$[0].version")
        .isEqualTo(0);
    owner
        .send(
            HttpMethod.PUT,
            path + "/STRIPE",
            Map.of(
                "settings", Map.of("publishableKey", StripeStub.PUBLISHABLE_KEY),
                "secrets",
                    Map.of("secretKey", SECRET_KEY, "webhookSecret", StripeStub.WEBHOOK_SECRET)),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.connected")
        .isEqualTo(true)
        .jsonPath("$.enabled")
        .isEqualTo(false)
        .jsonPath("$.secrets.secretKey")
        .isEqualTo("••••9876")
        .jsonPath("$.secrets.webhookSecret")
        .isEqualTo("••••");
    String listed =
        new String(
            owner.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody(),
            java.nio.charset.StandardCharsets.UTF_8);
    assertThat(listed).doesNotContain(SECRET_KEY).doesNotContain(StripeStub.WEBHOOK_SECRET);

    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance"))
            .willReturn(
                aResponse()
                    .withStatus(401)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"error\":{\"type\":\"invalid_request_error\"}}")));
    owner
        .post(path + "/STRIPE/test", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.connected")
        .isEqualTo(false);
    stripeApi.resetAll();
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance")).willReturn(okJson("{\"object\":\"balance\"}")));
    owner
        .post(path + "/STRIPE/test", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.connected")
        .isEqualTo(true);

    owner
        .send(
            HttpMethod.PUT,
            path + "/STRIPE",
            Map.of("enabled", true),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isEqualTo(412);
    owner
        .send(
            HttpMethod.PUT,
            path + "/STRIPE",
            Map.of("enabled", true),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"1\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true)
        .jsonPath("$.secrets.secretKey")
        .isEqualTo("••••9876");

    owner
        .send(HttpMethod.DELETE, path + "/STRIPE", null, headers -> {})
        .expectStatus()
        .isNoContent();
    owner
        .post(path + "/STRIPE/test", null)
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INTEGRATION_NOT_CONNECTED");
    owner.get(path).expectStatus().isOk().expectBody().jsonPath("$[0].connected").isEqualTo(false);

    owner
        .get("/api/v1/audit-events?action=INTEGRATION_TESTED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(2)
        .jsonPath("$.content[0].targetId")
        .isEqualTo(location + ":STRIPE");
    for (String action :
        new String[] {"INTEGRATION_CONNECTED", "INTEGRATION_CHANGED", "INTEGRATION_DISCONNECTED"}) {
      owner
          .get("/api/v1/audit-events?action=" + action)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.page.totalElements")
          .isEqualTo(1);
    }
  }

  @Test
  void managers_andOtherRestaurants_cannotSeeOrChangeIntegrations() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    String path = "/api/v1/locations/" + location + "/integrations";

    signIn(tenant, Role.MANAGER).get(path).expectStatus().isForbidden();
    browser(tenant).get(path).expectStatus().isUnauthorized();
    Tenant other = newTenant();
    signIn(other, Role.OWNER)
        .get(path)
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
  }

  private ApiSession signIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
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

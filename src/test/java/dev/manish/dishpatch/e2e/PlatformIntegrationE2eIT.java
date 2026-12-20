package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An operator connects, tests and disconnects a restaurant's Stripe account for it (KAN-161), with
 * Stripe's API stubbed: secrets go in but only come back masked, and the restaurant's audit log
 * records the operator.
 */
class PlatformIntegrationE2eIT extends ApiE2eTest {

  private static final String SECRET_KEY = "not-a-real-stripe-key-ends-4321";

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private WireMockServer stripeApi;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void operator_setsUpStripeWithoutSeeingSecrets() {
    String email = "ops-" + UUID.randomUUID() + "@example.com";
    operators.saveAndFlush(new Operator(email, passwordEncoder.encode(PASSWORD), "Olga"));
    Tenant restaurant = newTenant();
    ApiSession operator = browser(restaurant);
    operator.signInAsOperator(email, PASSWORD);
    String locations = "/api/v1/platform/tenants/" + restaurant.getId() + "/locations";
    String location =
        operator
            .post(
                locations,
                Map.of(
                    "slug", "quay",
                    "name", "Quay",
                    "address",
                        Map.of(
                            "line1", "3 Pier Rd",
                            "city", "Boston",
                            "region", "MA",
                            "postalCode", "02110",
                            "countryCode", "US"),
                    "phone", "+16175550126",
                    "timeZone", "America/New_York",
                    "currency", "USD",
                    "orderPrefix", "QY-"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    String path = locations + "/" + location + "/integrations";

    operator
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
        .jsonPath("$.secrets.secretKey")
        .isEqualTo("••••4321");
    String listed =
        new String(
            operator.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody(),
            StandardCharsets.UTF_8);
    assertThat(listed).doesNotContain(SECRET_KEY).doesNotContain(StripeStub.WEBHOOK_SECRET);

    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance")).willReturn(okJson("{\"object\":\"balance\"}")));
    operator
        .post(path + "/STRIPE/test", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.connected")
        .isEqualTo(true);
    operator
        .send(HttpMethod.DELETE, path + "/STRIPE", null, headers -> {})
        .expectStatus()
        .isNoContent();
    operator
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].connected")
        .isEqualTo(false);

    List<String> audit =
        JdbcClient.create(dataSource)
            .sql(
                "select distinct actor_type from audit_events where tenant_id = ?"
                    + " and action like 'INTEGRATION_%'")
            .param(restaurant.getId())
            .query(String.class)
            .list();
    assertThat(audit).containsExactly("OPERATOR");
    operator
        .get(
            "/api/v1/platform/tenants/"
                + UUID.randomUUID()
                + "/locations/"
                + location
                + "/integrations")
        .expectStatus()
        .isNotFound();
  }
}

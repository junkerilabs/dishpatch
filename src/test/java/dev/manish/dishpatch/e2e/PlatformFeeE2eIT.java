package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestLocations;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Platform operators keep Dishpatch fee tiers and processing rates (KAN-216): they add and list
 * them, correct one before it starts, and never change one in effect. Restaurant staff and
 * signed-out callers cannot reach them.
 */
class PlatformFeeE2eIT extends ApiE2eTest {

  private static final String TIERS = "/api/v1/platform/fees/tiers";
  private static final String RATES = "/api/v1/platform/fees/processing-rates";

  /** The flat $1.00 USD tier the migration seeds, in effect since 2026. */
  private static final String SEEDED_TIER = "0194a000-0000-7000-8000-000000000001";

  /** Starts long after any test runs, so these rows never price an order. */
  private static final String FAR_FUTURE = "2090-01-01T00:00:00Z";

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  @Test
  void operator_addsAndListsTiers_andCorrectsOneBeforeItStarts() {

    Map<?, ?> added =
        operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
            .post(TIERS, tier("GBP", "25.00", "1.00"))
            .expectStatus()
            .isCreated()
            .expectHeader()
            .valueEquals(HttpHeaders.ETAG, "\"0\"")
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody();
    assertThat(added.get("dishpatchFee")).isEqualTo("1.00");
    assertThat(added.get("inEffect")).isEqualTo(false);
    String id = added.get("id").toString();

    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .send(
            HttpMethod.PUT,
            "%s/%s".formatted(TIERS, id),
            tier("GBP", "30.00", "1.25"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.foodSubtotalFrom")
        .isEqualTo("30.00")
        .jsonPath("$.version")
        .isEqualTo(1);

    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .get(TIERS + "?currency=GBP")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[?(@.id == '%s')].dishpatchFee".formatted(id))
        .isEqualTo(List.of("1.25"));
  }

  @Test
  void tierInEffect_isNeverChanged() {
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .send(
            HttpMethod.PUT,
            "%s/%s".formatted(TIERS, SEEDED_TIER),
            tier("USD", "0.00", "5.00"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_ROW_IN_EFFECT");
  }

  @Test
  void newRow_cannotStartInThePast() {
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(
            TIERS,
            Map.of(
                "currency", "GBP",
                "foodSubtotalFrom", "10.00",
                "dishpatchFee", "0.50",
                "effectiveFrom", "2020-01-01T00:00:00Z"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_EFFECTIVE_DATE_PAST");
  }

  @Test
  void operator_correctsPlatformRateBeforeItStarts() {
    String id =
        operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
            .post(RATES, rate("correct_me", "0.029", "0.30"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();

    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .send(
            HttpMethod.PUT,
            "%s/%s".formatted(RATES, id),
            rate("correct_me", "0.025", "0.20"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.rate")
        .isEqualTo("0.025")
        .jsonPath("$.fixedFee")
        .isEqualTo("0.20");
  }

  @Test
  void unknownCurrency_andAmountFinerThanTheCurrency_areRefused() {
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .get(TIERS + "?currency=XYZ")
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_ROW_INVALID");
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(TIERS, tier("JPY", "2500.50", "100"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_ROW_INVALID");
  }

  @Test
  void malformedCurrency_isRefusedAsInvalid_notServerError() {
    // The staging security scan sent this: an expression-language probe in the currency.
    operator(List.of("OPERATOR"))
        .get(RATES + "?currency=zj%7B1123*6968%7Dzj")
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void rate_ofZeroIsAccepted_andOneOrMoreIsRefused() {
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(RATES, rate("zero_rate", "0", "0.00"))
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.rate")
        .isEqualTo("0");
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(RATES, rate("whole_rate", "1", "0.00"))
        .expectStatus()
        .isBadRequest();
  }

  @Test
  void operator_addsLocationRate_recordedInThatTenantsAuditLog() {
    Tenant tenant = newTenant();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID location = TestLocations.insert(jdbc, tenant.getId());
    String path =
        "/api/v1/platform/tenants/%s/locations/%s/processing-rates"
            .formatted(tenant.getId(), location);

    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(path, rate("card", "0.025", "0.25"))
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.locationId")
        .isEqualTo(location.toString())
        .jsonPath("$.paymentMethod")
        .isEqualTo("card");
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(
            "/api/v1/platform/tenants/%s/locations/%s/processing-rates"
                .formatted(tenant.getId(), UUID.randomUUID()),
            rate("card", "0.025", "0.25"))
        .expectStatus()
        .isEqualTo(422);
    operator(List.of("OPERATOR", "OPERATOR_ADMIN"))
        .post(RATES, rate(null, "0.028", "0.30"))
        .expectStatus()
        .isCreated();

    assertThat(
            jdbc.sql(
                    """
                    select count(*) from audit_events
                     where tenant_id = :tenantId and action = 'PROCESSING_RATE_ADDED'
                    """)
                .param("tenantId", tenant.getId())
                .query(Long.class)
                .single())
        .isOne();
  }

  @Test
  void staffTokens_signedOutCallers_andOperatorsWithoutTheRole_areRefused() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);

    owner.post(TIERS, tier("GBP", "25.00", "1.00")).expectStatus().isUnauthorized();
    owner.get(RATES).expectStatus().isUnauthorized();
    browser(tenant).get(TIERS).expectStatus().isUnauthorized();
    operator(List.of()).post(TIERS, tier("GBP", "25.00", "1.00")).expectStatus().isForbidden();
  }

  /**
   * A new session for an operator. The CSRF cookie comes from a tenant route, which refuses an
   * operator token, and a change rotates it, so each request gets a session of its own.
   */
  private ApiSession operator(List<String> roles) {
    ApiSession session = browser(newTenant());
    session.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    session.useAccessToken(tokens.issueForOperator(UUID.randomUUID(), roles).value());
    return session;
  }

  private static Map<String, String> tier(String currency, String from, String fee) {
    return Map.of(
        "currency", currency,
        "foodSubtotalFrom", from,
        "dishpatchFee", fee,
        "effectiveFrom", FAR_FUTURE);
  }

  private static Map<String, String> rate(String method, String rate, String fixedFee) {
    Map<String, String> body = new HashMap<>();
    body.put("currency", "GBP");
    body.put("rate", rate);
    body.put("fixedFee", fixedFee);
    body.put("effectiveFrom", FAR_FUTURE);
    if (method != null) {
      body.put("paymentMethod", method);
    }
    return body;
  }
}

package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestLocations;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A Dishpatch operator gives one location its own Dishpatch fee table (KAN-237): $0.50 under $25
 * and $2.00 from $25, which replaces the platform's flat $1.00 for that location, shows in its fee
 * preview and to its owner, is audited, and can be sent back to the platform default.
 */
class LocationFeeTierE2eIT extends ApiE2eTest {

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private String tiersPath;
  private JdbcClient jdbc;

  @BeforeEach
  void createLocation() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    location = TestLocations.insert(jdbc, tenant.getId());
    tiersPath =
        "/api/v1/platform/tenants/%s/locations/%s/fee-tiers".formatted(tenant.getId(), location);
  }

  @Test
  void operator_setsTheLocationsOwnTiers_whichReplaceTheDefault_andGoesBack() {
    String feesPath =
        "/api/v1/platform/tenants/%s/locations/%s/fees".formatted(tenant.getId(), location);
    operator()
        .get(feesPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.dishpatchFeeTiers.locationOwn")
        .isEqualTo(false)
        .jsonPath("$.dishpatchFeeTiers.tiers[0].dishpatchFee")
        .isEqualTo("1.00");

    setTiers(
            List.of(
                Map.of("foodSubtotalFrom", "25.00", "dishpatchFee", "2.00"),
                Map.of("foodSubtotalFrom", "0.00", "dishpatchFee", "0.50")))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(2)
        .jsonPath("$[0].dishpatchFee")
        .isEqualTo("0.50")
        .jsonPath("$[1].foodSubtotalFrom")
        .isEqualTo("25.00");

    operator()
        .get(feesPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.dishpatchFeeTiers.locationOwn")
        .isEqualTo(true)
        .jsonPath("$.previews[?(@.feePayer == 'CUSTOMER_PLATFORM_FEE')].dishpatchFee")
        .isEqualTo(List.of("2.00"));
    signedIn(Role.OWNER)
        .get("/api/v1/locations/%s/fees".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.dishpatchFeeTiers.tiers[*].dishpatchFee")
        .isEqualTo(List.of("0.50", "2.00"));
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from audit_events
                     where tenant_id = :tenantId and action = 'LOCATION_FEE_TIERS_SET'
                    """)
                .param("tenantId", tenant.getId())
                .query(Integer.class)
                .single())
        .isEqualTo(1);

    setTiers(List.of())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].dishpatchFee")
        .doesNotExist();
    operator()
        .get(feesPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.dishpatchFeeTiers.locationOwn")
        .isEqualTo(false);
  }

  @Test
  void restaurantStaffAndSignedOut_cannotSetTiers() {
    for (Role role : List.of(Role.OWNER, Role.MANAGER, Role.STAFF)) {
      signedIn(role)
          .send(HttpMethod.PUT, tiersPath, body(List.of()), headers -> {})
          .expectStatus()
          .isUnauthorized();
    }
    browser(tenant)
        .send(HttpMethod.PUT, tiersPath, body(List.of()), headers -> {})
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void aFutureTable_isReplacedAtTheSameStart_butOneInEffectNeverChanges() {
    String future = "2099-01-01T00:00:00Z";
    send(Map.of("currency", "USD", "effectiveFrom", future, "tiers", tiers("0.00", "0.75")))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].inEffect")
        .isEqualTo(false);
    send(Map.of("currency", "USD", "effectiveFrom", future, "tiers", tiers("0.00", "0.25")))
        .expectStatus()
        .isOk();
    operator()
        .get(tiersPath + "?currency=USD")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[*].dishpatchFee")
        .isEqualTo(List.of("0.25"));

    // A table in effect never changes: its start has passed, so setting it again is refused.
    String started =
        new String(
            send(Map.of("currency", "USD", "tiers", tiers("0.00", "0.60")))
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$[0].inEffect")
                .isEqualTo(true)
                .returnResult()
                .getResponseBody(),
            StandardCharsets.UTF_8);
    String start = JsonPath.read(started, "$[0].effectiveFrom");
    send(Map.of("currency", "USD", "effectiveFrom", start, "tiers", tiers("0.00", "0.10")))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_EFFECTIVE_DATE_PAST");
  }

  @Test
  void aTableInAnotherCurrencyThanTheLocations_isRefused() {
    send(Map.of("currency", "EUR", "tiers", tiers("0.00", "0.50")))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_ROW_INVALID");
    assertThat(
            jdbc.sql("select count(*) from platform_fee_tiers where location_id = :location")
                .param("location", location)
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void tiersWithTheSameThreshold_areRefused() {
    setTiers(
            List.of(
                Map.of("foodSubtotalFrom", "0.00", "dishpatchFee", "0.50"),
                Map.of("foodSubtotalFrom", "0.00", "dishpatchFee", "1.00")))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_ROW_INVALID");
  }

  private org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec setTiers(
      List<Map<String, String>> tiers) {
    return operator().send(HttpMethod.PUT, tiersPath, body(tiers), headers -> {});
  }

  private org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec send(
      Map<String, Object> request) {
    return operator().send(HttpMethod.PUT, tiersPath, request, headers -> {});
  }

  private static List<Map<String, String>> tiers(String from, String fee) {
    return List.of(Map.of("foodSubtotalFrom", from, "dishpatchFee", fee));
  }

  /** A table that takes effect now, so the reads right after it see it. */
  private static Map<String, Object> body(List<Map<String, String>> tiers) {
    return Map.of("currency", "USD", "tiers", tiers);
  }

  private ApiSession signedIn(Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  /** A new session for an operator, with the CSRF cookie fetched before the operator token. */
  private ApiSession operator() {
    ApiSession session = browser(newTenant());
    session.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    session.useAccessToken(
        tokens.issueForOperator(UUID.randomUUID(), OperatorRole.BILLING.tokenRoles()).value());
    return session;
  }
}

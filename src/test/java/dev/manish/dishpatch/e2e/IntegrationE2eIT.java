package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.jsonResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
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
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An owner (KAN-145) and a platform operator (KAN-161) connect, test, turn on and disconnect a
 * location's DoorDash account over real HTTP, with DoorDash stubbed: secrets go in but only come
 * back masked, a test asks DoorDash, and the restaurant's audit log names who did it.
 */
class IntegrationE2eIT extends ApiE2eTest {

  private static final String DOORDASH = "/DOORDASH";
  private static final Map<String, Object> CONNECT =
      Map.of("settings", DoorDashStub.SETTINGS, "secrets", DoorDashStub.SECRETS);

  @Autowired private DataSource dataSource;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @AfterEach
  void resetDoorDash() {
    DoorDashStub.SERVER.resetAll();
  }

  @Test
  void owner_connectsTestsAndDisconnectsDoorDash_andSecretsOnlyComeBackMasked() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    String path = "/api/v1/admin/locations/%s/integrations".formatted(location(tenant));

    owner
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].provider")
        .isEqualTo("DOORDASH")
        .jsonPath("$[0].connected")
        .isEqualTo(false)
        .jsonPath("$[0].version")
        .isEqualTo(0);
    put(owner, path, "\"0\"", CONNECT)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.connected")
        .isEqualTo(true)
        .jsonPath("$.enabled")
        .isEqualTo(false)
        .jsonPath("$.settings.keyId")
        .isEqualTo(DoorDashStub.SETTINGS.get("keyId"));
    assertSecretsAreMasked(owner, path);

    stubDoorDash(401);
    assertTested(owner, path, false);
    // DoorDash being down is tried three times (ADR 0014) before the answer.
    stubDoorDash(503);
    assertTested(owner, path, false);
    DoorDashStub.SERVER.verify(3, getRequestedFor(urlPathMatching("/drive/v2/deliveries/.*")));
    stubDoorDash(404);
    assertTested(owner, path, true);

    put(owner, path, "\"0\"", Map.of("enabled", true)).expectStatus().isEqualTo(412);
    put(owner, path, "\"1\"", Map.of("enabled", true))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true);

    owner
        .send(HttpMethod.DELETE, path + DOORDASH, null, headers -> {})
        .expectStatus()
        .isNoContent();
    owner
        .post(path + DOORDASH + "/test", null)
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INTEGRATION_NOT_CONNECTED");
    owner.get(path).expectStatus().isOk().expectBody().jsonPath("$[0].connected").isEqualTo(false);
    assertThat(audit(tenant))
        .containsExactlyInAnyOrder(
            "INTEGRATION_CONNECTED USER SUCCESS",
            "INTEGRATION_TESTED USER FAILURE",
            "INTEGRATION_TESTED USER FAILURE",
            "INTEGRATION_TESTED USER SUCCESS",
            "INTEGRATION_CHANGED USER SUCCESS",
            "INTEGRATION_DISCONNECTED USER SUCCESS");
  }

  @Test
  void owner_wrongOrMissingValues_areRefusedWithoutRepeatingSecrets() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    String path = "/api/v1/admin/locations/%s/integrations".formatted(location(tenant));
    String bearer = TestData.secret("Bearer ", 40);

    String refused =
        body(
            put(owner, path, "\"0\"", Map.of("secrets", Map.of("webhookAuthorization", bearer)))
                .expectStatus()
                .isEqualTo(422));
    assertThat(refused).contains("INTEGRATION_SETTING_INVALID").doesNotContain(bearer);
    put(owner, path, "\"0\"", Map.of("enabled", true))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INTEGRATION_INCOMPLETE");
    owner
        .send(HttpMethod.PUT, path + DOORDASH, Map.of("enabled", false), headers -> {})
        .expectStatus()
        .isEqualTo(428);
  }

  @Test
  void managersVisitorsAndOtherRestaurants_getNothing() {
    Tenant tenant = newTenant();
    UUID location = location(tenant);
    String path = "/api/v1/admin/locations/%s/integrations".formatted(location);
    put(signedIn(tenant, Role.OWNER), path, "\"0\"", CONNECT).expectStatus().isOk();

    ApiSession manager = signedIn(tenant, Role.MANAGER);
    manager.get(path).expectStatus().isForbidden();
    put(manager, path, "\"1\"", CONNECT).expectStatus().isForbidden();
    browser(tenant).get(path).expectStatus().isUnauthorized();
    ApiSession stranger = signedIn(newTenant(), Role.OWNER);
    stranger.get(path).expectStatus().isNotFound();
    put(stranger, path, "\"1\"", CONNECT).expectStatus().isNotFound();
  }

  @Test
  void operator_setsUpDoorDashForTheRestaurantWithoutSeeingSecrets() {
    Tenant tenant = newTenant();
    UUID location = location(tenant);
    ApiSession admin = operator(tenant, OperatorRole.ADMIN);
    String path =
        "/api/v1/platform/tenants/%s/locations/%s/integrations".formatted(tenant.getId(), location);

    put(admin, path, "\"0\"", CONNECT).expectStatus().isOk();
    assertSecretsAreMasked(admin, path);
    stubDoorDash(404);
    assertTested(admin, path, true);

    ApiSession support = operator(tenant, OperatorRole.SUPPORT);
    assertSecretsAreMasked(support, path);
    put(support, path, "\"1\"", Map.of("enabled", true)).expectStatus().isForbidden();
    signedIn(tenant, Role.OWNER).get(path).expectStatus().isUnauthorized();

    admin
        .send(HttpMethod.DELETE, path + DOORDASH, null, headers -> {})
        .expectStatus()
        .isNoContent();
    assertThat(audit(tenant))
        .containsExactlyInAnyOrder(
            "INTEGRATION_CONNECTED OPERATOR SUCCESS",
            "INTEGRATION_TESTED OPERATOR SUCCESS",
            "INTEGRATION_DISCONNECTED OPERATOR SUCCESS");
    admin
        .get(path.replace(tenant.getId().toString(), UUID.randomUUID().toString()))
        .expectStatus()
        .isNotFound();
  }

  private void stubDoorDash(int status) {
    DoorDashStub.SERVER.resetAll();
    DoorDashStub.SERVER.stubFor(
        get(urlPathMatching("/drive/v2/deliveries/.*"))
            .willReturn(jsonResponse("{\"code\":\"stub\",\"message\":\"Stub\"}", status)));
  }

  private static ResponseSpec put(ApiSession session, String path, String version, Object body) {
    return session.send(
        HttpMethod.PUT,
        path + DOORDASH,
        body,
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static void assertTested(ApiSession session, String path, boolean connected) {
    session
        .post(path + DOORDASH + "/test", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.connected")
        .isEqualTo(connected);
  }

  private static void assertSecretsAreMasked(ApiSession session, String path) {
    String listed = body(session.get(path).expectStatus().isOk());
    assertThat(listed)
        .contains(
            "••••"
                + DoorDashStub.SIGNING_SECRET.substring(DoorDashStub.SIGNING_SECRET.length() - 4))
        .doesNotContain(DoorDashStub.SIGNING_SECRET)
        .doesNotContain(DoorDashStub.WEBHOOK_AUTHORIZATION);
  }

  private static String body(ResponseSpec response) {
    return new String(
        response.expectBody().returnResult().getResponseBody(), StandardCharsets.UTF_8);
  }

  /** Each integration action in the restaurant's audit log, with who did it and how it ended. */
  private List<String> audit(Tenant tenant) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action || ' ' || actor_type || ' ' || outcome from audit_events
            where tenant_id = :tenant and action like 'INTEGRATION_%'
            """)
        .param("tenant", tenant.getId())
        .query(String.class)
        .list();
  }

  private UUID location(Tenant tenant) {
    return TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private ApiSession operator(Tenant tenant, OperatorRole role) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), TestData.fullName(), role));
    ApiSession session = browser(tenant);
    session.signInAsOperator(email, PASSWORD);
    return session;
  }
}

package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.identity.api.OperatorSignInController;
import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestLocations;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Sign-in over real HTTP while every one needs a bot check, for customers, staff and operators
 * (KAN-411). {@link TurnstileE2eIT} covers sign-in with those settings off, and what happens when
 * Cloudflare is slow or down.
 */
class EverySignInCheckE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;

  /** Cloudflare's siteverify endpoint; a token is valid for the form it is named after. */
  private static final WireMockServer CLOUDFLARE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort().http2PlainDisabled(true));

  @Autowired private SchemaOwner schemaOwner;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @DynamicPropertySource
  static void turnstile(DynamicPropertyRegistry registry) {
    String secret = TestData.secret("0x", 32);
    registry.add("dishpatch.security.turnstile.enabled", () -> "true");
    registry.add("dishpatch.security.turnstile.secret-key", () -> secret);
    registry.add("dishpatch.security.turnstile.every-sign-in", () -> "true");
    registry.add("dishpatch.security.turnstile.operator-sign-in", () -> "true");
    CLOUDFLARE.start();
    registry.add("spring.http.serviceclient.turnstile.base-url", CLOUDFLARE::baseUrl);
  }

  @BeforeAll
  static void solveTokensNamedAfterTheirForm() {
    for (String form : List.of("sign-in", "operator-sign-in")) {
      CLOUDFLARE.stubFor(
          post(urlPathEqualTo("/turnstile/v0/siteverify"))
              .withRequestBody(matchingJsonPath("$.response", equalTo(form)))
              .willReturn(
                  okJson(
                      """
                      {"success": true, "error-codes": [], "hostname": "shop.e2e.test",
                       "action": "%s"}
                      """
                          .formatted(form))));
    }
  }

  @AfterAll
  static void stopCloudflare() {
    CLOUDFLARE.stop();
  }

  @ParameterizedTest
  @EnumSource(
      value = Role.class,
      names = {"CUSTOMER", "STAFF"})
  void signIn_needsTokenFromTheFirstTry(Role role) {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession browser = browser(tenant);

    assertRefused(browser, AUTH + "/login", email, "TURNSTILE_REQUIRED");
    browser.useTurnstileToken("operator-sign-in");
    assertRefused(browser, AUTH + "/login", email, "TURNSTILE_FAILED");
    browser.useTurnstileToken("sign-in");
    browser.signIn(email, PASSWORD);

    browser.get("/api/v1/me").expectStatus().isOk();
    // Staying signed in needs no token.
    browser.useTurnstileToken(null);
    browser.post(AUTH + "/refresh", null).expectStatus().isOk();
  }

  /** An app is no way round the check. */
  @Test
  void appSignIn_needsTokenFromTheFirstTry() {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, Role.STAFF);
    String login = "/api/v1/auth/app/login";
    ApiSession app = browser(tenant);

    assertRefused(app, login, email, "TURNSTILE_REQUIRED");
    app.useTurnstileToken("operator-sign-in");
    assertRefused(app, login, email, "TURNSTILE_FAILED");
    app.useTurnstileToken("sign-in");

    app.post(login, Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refreshToken")
        .isNotEmpty();
  }

  /**
   * A tablet cannot show the check, so a manager makes a code in the admin, behind it, and types
   * that on the tablet (KAN-386).
   */
  @Test
  void codeFromTheAdmin_pairsDeviceThatCannotShowTheCheck() {
    Tenant tenant = newTenant();
    final UUID location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession admin = browser(tenant);
    admin.useTurnstileToken("sign-in");
    admin.signIn(email, PASSWORD);
    Map<?, ?> made =
        admin
            .post(
                "/api/v1/admin/locations/%s/device-pairing-codes".formatted(location),
                Map.of("name", "Wok line", "kind", "KITCHEN"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody();

    browser(tenant)
        .post("/api/v1/auth/device/pairing", Map.of("code", made.get("code")))
        .expectStatus()
        .isCreated();
  }

  @Test
  void operatorSignIn_needsTokenForThePasswordStep() {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.SUPPORT));
    ApiSession console = browser(newTenant());
    String login = "%s/login".formatted(OperatorSignInController.AUTH_PATH);

    assertRefused(console, login, email, "TURNSTILE_REQUIRED");
    console.useTurnstileToken("sign-in");
    assertRefused(console, login, email, "TURNSTILE_FAILED");
    console.useTurnstileToken("operator-sign-in");
    console.signInAsOperator(email, PASSWORD);

    console.get("/api/v1/platform/tenants").expectStatus().isOk();
  }

  private static void assertRefused(ApiSession browser, String login, String email, String code) {
    browser
        .post(login, Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
  }
}

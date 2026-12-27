package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

/**
 * What every API response has in common, seen from outside over real HTTP: KAN-39 (problem
 * details), KAN-40 (validation errors with field errors), KAN-43 (request ids), KAN-44 (security
 * headers and CORS), KAN-45 (request size limits) and KAN-64 (deny by default).
 */
class HttpEdgeE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;

  @Test
  void invalidBody_isValidationProblemNamingTheFields() {
    browser(newTenant())
        .post(AUTH + "/register", Map.of("email", "not-an-email", "password", PASSWORD))
        .expectStatus()
        .isBadRequest()
        .expectHeader()
        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED")
        .jsonPath("$.errors[?(@.field == 'email')]")
        .exists()
        .jsonPath("$.errors[?(@.field == 'name')]")
        .exists()
        .jsonPath("$.requestId")
        .isNotEmpty();
  }

  @Test
  void requestId_fromTheCaller_isEchoedInTheHeaderAndTheProblem() {
    browser(newTenant())
        .send(
            HttpMethod.POST,
            AUTH + "/login",
            Map.of("email", newEmail(), "password", PASSWORD),
            headers -> headers.set(RequestIdFilter.HEADER, "req-e2e-edge-1"))
        .expectStatus()
        .isUnauthorized()
        .expectHeader()
        .valueEquals(RequestIdFilter.HEADER, "req-e2e-edge-1")
        .expectBody()
        .jsonPath("$.requestId")
        .isEqualTo("req-e2e-edge-1");
  }

  @Test
  void requestId_missing_isGenerated() {
    String requestId =
        browser(newTenant())
            .get(AUTH + "/csrf")
            .expectStatus()
            .isNoContent()
            .returnResult()
            .getResponseHeaders()
            .getFirst(RequestIdFilter.HEADER);

    assertThat(requestId).isNotBlank();
  }

  @Test
  void apiResponses_carryTheSecurityHeaders() {
    browser(newTenant())
        .get(AUTH + "/csrf")
        .expectStatus()
        .isNoContent()
        .expectHeader()
        .valueEquals("X-Content-Type-Options", "nosniff")
        .expectHeader()
        .valueEquals("X-Frame-Options", "DENY")
        .expectHeader()
        .valueEquals("Referrer-Policy", "no-referrer")
        .expectHeader()
        .valueEquals("Cross-Origin-Resource-Policy", "same-origin")
        .expectHeader()
        .exists("Content-Security-Policy")
        .expectHeader()
        .value(
            HttpHeaders.SET_COOKIE,
            cookie ->
                assertThat(cookie)
                    .startsWith("__Host-XSRF-TOKEN=")
                    .contains("Path=/;")
                    .doesNotContain("Domain")
                    .contains("Secure")
                    .contains("SameSite=Strict")
                    .doesNotContain("HttpOnly"));
  }

  @Test
  void preflight_fromAllowedOrigin_isAllowedWithCredentials() {
    client
        .options()
        .uri(AUTH + "/login")
        .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN)
        .expectHeader()
        .valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
  }

  @Test
  void preflight_fromOtherOrigin_isRefused() {
    client
        .options()
        .uri(AUTH + "/login")
        .header(HttpHeaders.ORIGIN, "https://elsewhere.example")
        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
        .exchange()
        .expectStatus()
        .isForbidden()
        .expectHeader()
        .doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
  }

  @Test
  void bodyOverTheJsonLimit_isPayloadTooLarge() {
    browser(newTenant())
        .post(
            AUTH + "/register",
            Map.of("email", newEmail(), "password", PASSWORD, "name", "x".repeat(110_000)))
        .expectStatus()
        .isEqualTo(413)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYLOAD_TOO_LARGE");
  }

  @Test
  void signingKeys_areOpenToAnyoneAndEmptyWhileSecretsSign() {
    // KAN-183: no private key is set here, so nothing is published and no secret ever is.
    browser(newTenant())
        .get("/.well-known/jwks/customer")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.keys")
        .isEmpty();
  }

  @Test
  void unknownApiPath_isUnauthorizedBeforeItIsLookedUp() {
    Tenant tenant = newTenant();

    client
        .get()
        .uri("/api/v1/no-such-thing")
        .header(TenantFilter.HEADER, tenant.getSlug())
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectHeader()
        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
  }
}

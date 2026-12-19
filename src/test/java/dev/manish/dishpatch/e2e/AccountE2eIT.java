package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.OpenApiContract;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signing up, signing in, staying signed in and signing out over real HTTP: KAN-55 (access tokens),
 * KAN-56 (password checks), KAN-58 (register and login), KAN-60 (refresh and logout) and KAN-64
 * (deny by default and CSRF).
 */
class AccountE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;
  private static final String PROFILE = "/api/v1/me";

  @Test
  void customer_signsUpSignsInRefreshesAndSignsOut() {
    ApiSession browser = browser(newTenant());
    String email = newEmail();

    register(browser, email, PASSWORD).expectStatus().isAccepted();
    browser.signIn(email, PASSWORD);
    browser
        .get(PROFILE)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.email")
        .isEqualTo(email)
        .jsonPath("$.roles[0]")
        .isEqualTo("CUSTOMER");

    String firstRefresh = browser.refreshToken();
    browser.post(AUTH + "/refresh", null).expectStatus().isOk();
    assertThat(browser.refreshToken()).isNotNull().isNotEqualTo(firstRefresh);
    browser.get(PROFILE).expectStatus().isOk();

    String current = browser.refreshToken();
    browser.post(AUTH + "/logout", null).expectStatus().isNoContent();
    assertThat(browser.refreshToken()).isNull();
    browser.useRefreshToken(current);
    browser
        .post(AUTH + "/refresh", null)
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_REFRESH_TOKEN");
  }

  @Test
  void accessTokens_carryTheAudienceTenantAndRolesOfTheAccount() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String customerEmail = newEmail();
    ApiSession customer = browser(tenant);
    register(customer, customerEmail, PASSWORD).expectStatus().isAccepted();

    JsonNode customerClaims = claims(customer.signIn(customerEmail, PASSWORD));
    JsonNode ownerClaims = claims(browser(tenant).signIn(ownerEmail, PASSWORD));

    assertThat(customerClaims.path("aud").asString()).isEqualTo("customer");
    assertThat(customerClaims.path("tenant").asString()).isEqualTo(tenant.getId().toString());
    assertThat(ownerClaims.path("aud").asString()).isEqualTo("staff");
    assertThat(ownerClaims.path("roles").get(0).asString()).isEqualTo("OWNER");
  }

  @Test
  void logoutAll_endsTheSessionsOfEveryBrowser() {
    Tenant tenant = newTenant();
    String email = newEmail();
    ApiSession laptop = browser(tenant);
    register(laptop, email, PASSWORD).expectStatus().isAccepted();
    laptop.signIn(email, PASSWORD);
    ApiSession phone = browser(tenant);
    phone.signIn(email, PASSWORD);

    laptop.post(AUTH + "/logout-all", null).expectStatus().isNoContent();

    phone.post(AUTH + "/refresh", null).expectStatus().isUnauthorized();
  }

  @Test
  void login_wrongPasswordAndUnknownEmail_getTheSameProblem() {
    ApiSession browser = browser(newTenant());
    String email = newEmail();
    register(browser, email, PASSWORD).expectStatus().isAccepted();

    String wrongPassword = refusedLogin(browser, email, "not the password");
    String unknownEmail = refusedLogin(browser, newEmail(), PASSWORD);

    assertThat(wrongPassword).isEqualTo(unknownEmail).isEqualTo("INVALID_CREDENTIALS");
  }

  @Test
  void login_fiveWrongPasswords_locksTheAccount() {
    ApiSession browser = browser(newTenant());
    String email = newEmail();
    register(browser, email, PASSWORD).expectStatus().isAccepted();

    for (int attempt = 0; attempt < 5; attempt++) {
      refusedLogin(browser, email, "not the password");
    }

    assertThat(refusedLogin(browser, email, PASSWORD)).isEqualTo("INVALID_CREDENTIALS");
  }

  @Test
  void register_compromisedPassword_isRefused() {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(true));
    ApiSession browser = browser(newTenant());

    register(browser, newEmail(), PASSWORD)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PASSWORD_COMPROMISED");
  }

  @Test
  void profile_withoutAccessToken_isUnauthorized() {
    browser(newTenant())
        .get(PROFILE)
        .expectStatus()
        .isUnauthorized()
        .expectHeader()
        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
  }

  @Test
  void login_withoutCsrfToken_isForbidden() {
    Tenant tenant = newTenant();

    client
        .post()
        .uri(AUTH + "/login")
        .header(TenantFilter.HEADER, tenant.getSlug())
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("email", newEmail(), "password", PASSWORD))
        .exchange()
        .expectAll(OpenApiContract.conformsToContract())
        .expectStatus()
        .isForbidden();
  }

  private static ResponseSpec register(ApiSession browser, String email, String password) {
    return browser.post(
        AUTH + "/register", Map.of("email", email, "password", password, "name", "Ana"));
  }

  /** Attempts a sign-in that must fail and returns the problem's code. */
  private static String refusedLogin(ApiSession browser, String email, String password) {
    byte[] body =
        browser
            .post(AUTH + "/login", Map.of("email", email, "password", password))
            .expectStatus()
            .isUnauthorized()
            .expectBody()
            .returnResult()
            .getResponseBody();
    return JsonMapper.shared().readTree(body).path("code").asString();
  }

  private static JsonNode claims(String accessToken) {
    // A JWT is header.payload.signature; the limit keeps empty parts instead of dropping them.
    String payload = accessToken.split("\\.", -1)[1];
    return JsonMapper.shared()
        .readTree(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8));
  }
}

package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.OpenApiContract.conformsToContract;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Every API request names its restaurant, and nothing crosses from one restaurant to another, over
 * real HTTP: KAN-50 (resolve and require the tenant) and KAN-54 (tenant isolation).
 */
class TenancyE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;
  private static final String PROFILE = "/api/v1/me";

  @Test
  void request_withoutTenant_isTenantRequired() {
    client
        .get()
        .uri(AUTH + "/csrf")
        .exchange()
        .expectAll(conformsToContract())
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TENANT_REQUIRED");
  }

  @Test
  void request_forUnknownTenant_isTenantNotFound() {
    client
        .get()
        .uri(AUTH + "/csrf")
        .header(TenantFilter.HEADER, "no-such-restaurant")
        .exchange()
        .expectAll(conformsToContract())
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TENANT_NOT_FOUND");
  }

  @Test
  void accessToken_ofOneRestaurant_isRefusedByAnother() {
    Tenant mine = newTenant();
    String email = newEmail();
    ApiSession browser = signedUp(mine, email, PASSWORD);
    ApiSession elsewhere = browser(newTenant());
    elsewhere.useAccessToken(browser.accessToken());

    elsewhere
        .get(PROFILE)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TENANT_MISMATCH");
  }

  @Test
  void sameEmail_atTwoRestaurants_isTwoSeparateAccounts() {
    Tenant first = newTenant();
    Tenant second = newTenant();
    String email = newEmail();
    ApiSession atFirst = signedUp(first, email, PASSWORD);
    String otherPassword = TestData.password();
    ApiSession atSecond = signedUp(second, email, otherPassword);

    browser(first)
        .post(AUTH + "/login", Map.of("email", email, "password", otherPassword))
        .expectStatus()
        .isUnauthorized();
    String firstId = profileId(atFirst);
    String secondId = profileId(atSecond);
    assertThat(firstId).isNotEqualTo(secondId);
  }

  private ApiSession signedUp(Tenant tenant, String email, String password) {
    ApiSession browser = browser(tenant);
    browser
        .post(AUTH + "/register", Map.of("email", email, "password", password, "name", "Ana"))
        .expectStatus()
        .isAccepted();
    browser.signIn(email, password);
    return browser;
  }

  private static String profileId(ApiSession browser) {
    return browser
        .get(PROFILE)
        .expectStatus()
        .isOk()
        .returnResult(Map.class)
        .getResponseBody()
        .get("id")
        .toString();
  }
}

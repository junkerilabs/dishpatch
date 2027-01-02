package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Email verification over real HTTP (KAN-241): a new customer confirms their address before they
 * can order, save addresses or use loyalty, and signing up with a taken address tells only the
 * address's owner.
 */
class EmailVerificationE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;
  private static final String NOT_VERIFIED = "EMAIL_NOT_VERIFIED";

  @Test
  void newCustomer_isHeldBackUntilTheEmailIsConfirmed_thenOrdersAndSavesAddresses() {
    Tenant tenant = newTenant();
    ApiSession browser = browser(tenant);
    String email = newEmail();
    signUp(browser, email);
    browser.signIn(email, PASSWORD);

    refusedAsUnverified(browser.get("/api/v1/me/addresses"));
    refusedAsUnverified(browser.get("/api/v1/loyalty/me"));
    refusedAsUnverified(
        browser.post(
            "/api/v1/locations/%s/orders".formatted(UUID.randomUUID()),
            Map.of(
                "fulfillment",
                "PICKUP",
                "paymentMethod",
                "ONLINE",
                "lines",
                List.of(Map.of("itemId", UUID.randomUUID(), "quantity", 1)))));
    browser.get("/api/v1/me").expectBody().jsonPath("$.emailVerified").isEqualTo(false);
    browser.post("/api/v1/me/email/verification", null).expectStatus().isAccepted();

    confirmEmail(browser, email);
    browser.post(AUTH + "/refresh", null).expectStatus().isOk();

    browser.get("/api/v1/me").expectBody().jsonPath("$.emailVerified").isEqualTo(true);
    browser.get("/api/v1/me/addresses").expectStatus().isOk();
    browser
        .post(
            "/api/v1/me/addresses",
            Map.of(
                "label", "Home",
                "line1", "1 Main St",
                "city", "Austin",
                "region", "TX",
                "postalCode", "78701",
                "countryCode", "US",
                "isDefault", true))
        .expectStatus()
        .isCreated();
  }

  @Test
  void verify_usedOrUnknownToken_isRefused() {
    Tenant tenant = newTenant();
    ApiSession browser = browser(tenant);
    String email = newEmail();
    signUp(browser, email);
    String token =
        Mailbox.find(TOKEN_PARAM, text(mailbox().await("Confirm your email address", email)));

    browser.post(AUTH + "/email/verify", Map.of("token", token)).expectStatus().isNoContent();
    for (String used : List.of(token, TestData.secret("", 43))) {
      browser
          .post(AUTH + "/email/verify", Map.of("token", used))
          .expectStatus()
          .isEqualTo(422)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("INVALID_VERIFICATION_TOKEN");
    }
  }

  @Test
  void signUpWithTakenAddress_answersLikeNewAddress_andTellsOnlyTheOwner() {
    Tenant tenant = newTenant();
    String email = newEmail();
    ApiSession owner = browser(tenant);
    byte[] first = signUp(owner, email);
    confirmEmail(owner, email);

    byte[] second = signUp(browser(tenant), email);

    assertThat(second).isEqualTo(first);
    String notice = text(mailbox().await("Someone tried to sign up with your email", email));
    assertThat(notice).contains("already has one").contains("?token=");
    owner.signIn(email, PASSWORD);
  }

  /** The links open in the restaurant's app, which has no cookies (KAN-431). */
  @Test
  void emailLinksInTheApp_confirmTheEmail_andSetNewPassword() {
    Tenant tenant = newTenant();
    String email = newEmail();
    final String newPassword = TestData.password();
    app(tenant, "/register", Map.of("email", email, "password", PASSWORD, "name", "Ana"), 202);

    app(
        tenant,
        "/email/verify",
        Map.of("token", emailed("Confirm your email address", email)),
        204);
    app(tenant, "/password/forgot", Map.of("email", email), 202);
    app(
        tenant,
        "/password/reset",
        Map.of("token", emailed("Reset your password", email), "password", newPassword),
        204);

    app(tenant, "/app/login", Map.of("email", email, "password", newPassword), 200);
  }

  private String emailed(String subject, String email) {
    return Mailbox.find(TOKEN_PARAM, text(mailbox().await(subject, email)));
  }

  private void app(Tenant tenant, String path, Map<String, Object> body, int status) {
    client
        .post()
        .uri(AUTH + path)
        .header("X-Tenant", tenant.getSlug())
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .exchange()
        .expectStatus()
        .isEqualTo(status);
  }

  private static byte[] signUp(ApiSession browser, String email) {
    return browser
        .post(AUTH + "/register", Map.of("email", email, "password", PASSWORD, "name", "Ana"))
        .expectStatus()
        .isAccepted()
        .expectBody()
        .returnResult()
        .getResponseBody();
  }

  private static void refusedAsUnverified(ResponseSpec response) {
    response.expectStatus().isForbidden().expectBody().jsonPath("$.code").isEqualTo(NOT_VERIFIED);
  }
}

package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Forgetting, resetting and changing a password over real HTTP, with the emails sent by the
 * background tasks: KAN-62 (password flows) and KAN-61 (transactional email through db-scheduler
 * tasks, KAN-104).
 */
class PasswordE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;
  private static final String NEW_PASSWORD = TestData.password();
  private static final Pattern TOKEN = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @Test
  void forgotThenReset_setsTheNewPassword_endsSessions_andConfirmsByEmail() {
    Tenant tenant = newTenant();
    String email = newEmail();
    final ApiSession phone = signedUp(tenant, email);
    ApiSession browser = browser(tenant);

    browser.post(AUTH + "/password/forgot", Map.of("email", email)).expectStatus().isAccepted();
    String link = text(mailbox().await("Reset your password", email));
    browser
        .post(
            AUTH + "/password/reset",
            Map.of("token", Mailbox.find(TOKEN, link), "password", NEW_PASSWORD))
        .expectStatus()
        .isNoContent();

    browser
        .post(AUTH + "/login", Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isUnauthorized();
    browser.signIn(email, NEW_PASSWORD);
    phone.post(AUTH + "/refresh", null).expectStatus().isUnauthorized();
    assertThat(text(mailbox().await("Your password was changed", email)))
        .contains("was just changed");
  }

  @Test
  void forgot_unknownEmail_answersLikeKnownEmail() {
    Tenant tenant = newTenant();
    String email = newEmail();
    signedUp(tenant, email);
    ApiSession browser = browser(tenant);

    byte[] unknown = forgot(browser, newEmail());
    byte[] known = forgot(browser, email);

    assertThat(unknown).isEqualTo(known).isEmpty();
  }

  @Test
  void change_keepsThisBrowserSignedIn_endsOtherSessions_andConfirmsByEmail() {
    Tenant tenant = newTenant();
    String email = newEmail();
    ApiSession laptop = signedUp(tenant, email);
    ApiSession phone = browser(tenant);
    phone.signIn(email, PASSWORD);
    String before = laptop.refreshToken();

    laptop
        .post(
            AUTH + "/password/change",
            Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))
        .expectStatus()
        .isOk();

    // The access token can repeat within the same second, the refresh cookie never does.
    assertThat(laptop.refreshToken()).isNotNull().isNotEqualTo(before);
    laptop.post(AUTH + "/refresh", null).expectStatus().isOk();
    phone.post(AUTH + "/refresh", null).expectStatus().isUnauthorized();
    browser(tenant).signIn(email, NEW_PASSWORD);
    mailbox().await("Your password was changed", email);
  }

  @Test
  void change_oldAccessTokenIsRefusedAtOnce() {
    Tenant tenant = newTenant();
    String email = newEmail();
    ApiSession laptop = signedUp(tenant, email);
    ApiSession phone = browser(tenant);
    String oldToken = phone.signIn(email, PASSWORD);
    phone.get("/api/v1/me").expectStatus().isOk();

    laptop
        .post(
            AUTH + "/password/change",
            Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))
        .expectStatus()
        .isOk();

    // The phone's access token names the old token version (KAN-249).
    phone.useAccessToken(oldToken);
    phone.get("/api/v1/me").expectStatus().isUnauthorized();
    laptop.get("/api/v1/me").expectStatus().isOk();
  }

  @Test
  void change_wrongCurrentPassword_isRefused() {
    ApiSession browser = signedUp(newTenant(), newEmail());

    browser
        .post(
            AUTH + "/password/change",
            Map.of("currentPassword", WRONG_PASSWORD, "newPassword", NEW_PASSWORD))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("CURRENT_PASSWORD_INCORRECT");
  }

  @Test
  void forgot_repeatedRequests_stayAcceptedPastTheCap() {
    Tenant tenant = newTenant();
    String email = newEmail();
    signedUp(tenant, email);
    ApiSession browser = browser(tenant);

    // Past the hourly cap the answer stays the same and no more email is scheduled (KAN-251).
    for (int i = 0; i < 5; i++) {
      forgot(browser, email);
    }
    mailbox().await("Reset your password", email);
    browser.signIn(email, PASSWORD);
  }

  /** Signs up a customer through the API and returns their signed-in browser. */
  private ApiSession signedUp(Tenant tenant, String email) {
    ApiSession browser = browser(tenant);
    browser
        .post(AUTH + "/register", Map.of("email", email, "password", PASSWORD, "name", "Ana"))
        .expectStatus()
        .isAccepted();
    browser.signIn(email, PASSWORD);
    return browser;
  }

  private static byte[] forgot(ApiSession browser, String email) {
    return browser
        .post(AUTH + "/password/forgot", Map.of("email", email))
        .expectStatus()
        .isAccepted()
        .expectBody()
        .returnResult()
        .getResponseBodyContent();
  }
}

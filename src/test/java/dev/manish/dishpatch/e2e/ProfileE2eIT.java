package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Reading and changing the signed-in user's profile and email over real HTTP (KAN-63), with the
 * confirmation emails sent by the background tasks (KAN-61).
 */
class ProfileE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;
  private static final String PROFILE = "/api/v1/me";
  private static final MediaType MERGE_PATCH =
      MediaType.parseMediaType("application/merge-patch+json");
  private static final Pattern TOKEN = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @Test
  void rename_withTheCurrentVersion_changesTheName() {
    ApiSession browser = signedUp(newTenant(), newEmail());
    String version = version(browser);

    String newVersion =
        rename(browser, "Ana Lima", version)
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.name")
            .isEqualTo("Ana Lima")
            .returnResult()
            .getResponseHeaders()
            .getETag();

    assertThat(newVersion).isNotNull().isNotEqualTo(version);
    browser.get(PROFILE).expectBody().jsonPath("$.name").isEqualTo("Ana Lima");
  }

  @Test
  void rename_withAnOldVersion_isRefused() {
    ApiSession browser = signedUp(newTenant(), newEmail());
    String version = version(browser);
    rename(browser, "Ana Lima", version).expectStatus().isOk();

    rename(browser, "Ana Souza", version).expectStatus().isEqualTo(412);
  }

  @Test
  void rename_withoutVersion_isRefused() {
    ApiSession browser = signedUp(newTenant(), newEmail());

    rename(browser, "Ana Lima", null).expectStatus().isEqualTo(428);
  }

  @Test
  void changeEmail_thenConfirm_switchesTheSignInEmailAndTellsTheOldAddress() {
    Tenant tenant = newTenant();
    String oldEmail = newEmail();
    String newEmail = newEmail();
    ApiSession browser = signedUp(tenant, oldEmail);

    browser
        .post(PROFILE + "/email", Map.of("currentPassword", PASSWORD, "newEmail", newEmail))
        .expectStatus()
        .isAccepted();
    String link = text(mailbox().await("Confirm your new email address", newEmail));
    browser
        .post(AUTH + "/email/confirm", Map.of("token", Mailbox.find(TOKEN, link)))
        .expectStatus()
        .isNoContent();

    ApiSession other = browser(tenant);
    other
        .post(AUTH + "/login", Map.of("email", oldEmail, "password", PASSWORD))
        .expectStatus()
        .isUnauthorized();
    other.signIn(newEmail, PASSWORD);
    other
        .get(PROFILE)
        .expectBody()
        .jsonPath("$.email")
        .isEqualTo(newEmail)
        .jsonPath("$.emailVerified")
        .isEqualTo(true);
    assertThat(text(mailbox().await("Your sign-in email was changed", oldEmail)))
        .contains("signs in with a different email address");
  }

  private ApiSession signedUp(Tenant tenant, String email) {
    ApiSession browser = browser(tenant);
    browser
        .post(AUTH + "/register", Map.of("email", email, "password", PASSWORD, "name", "Ana"))
        .expectStatus()
        .isAccepted();
    browser.signIn(email, PASSWORD);
    return browser;
  }

  private static String version(ApiSession browser) {
    return browser.get(PROFILE).expectStatus().isOk().returnResult().getResponseHeaders().getETag();
  }

  private static ResponseSpec rename(ApiSession browser, String name, String version) {
    return browser.send(
        HttpMethod.PATCH,
        PROFILE,
        Map.of("name", name),
        headers -> {
          headers.setContentType(MERGE_PATCH);
          if (version != null) {
            headers.setIfMatch(version);
          }
        });
  }
}

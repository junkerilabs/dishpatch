package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An administrator invites a colleague, who chooses a password with the emailed link and signs in;
 * the administrator sees them signed in and ends their session (KAN-321).
 */
class PlatformOperatorE2eIT extends ApiE2eTest {

  private static final String OPERATORS = "/api/v1/platform/operators";

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void administrator_invitesColleagueAndSeesThemSignIn() {
    String adminEmail = newEmail();
    operators.saveAndFlush(
        new Operator(
            adminEmail, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.ADMIN));
    ApiSession admin = browser(newTenant());
    admin.signInAsOperator(adminEmail, PASSWORD);
    admin
        .get("%s/me".formatted(OPERATORS))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.email")
        .isEqualTo(adminEmail)
        .jsonPath("$.role")
        .isEqualTo("ADMIN")
        .jsonPath("$.signedIn")
        .isEqualTo(true);

    String email = newEmail();
    String id =
        admin
            .post(OPERATORS, Map.of("email", email, "name", TestData.fullName(), "role", "SUPPORT"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    // The colleague chooses a password with the emailed link, before they can sign in.
    String mail = Mailbox.text(mailbox().await("You were added as a platform operator", email));
    ApiSession colleague = browser(newTenant());
    colleague
        .post(
            "/api/v1/platform/auth/invitation",
            Map.of("token", Mailbox.find(TOKEN_PARAM, mail), "password", PASSWORD))
        .expectStatus()
        .isNoContent();
    expectSignedIn(admin, id, false);

    admin
        .get("%s?size=100".formatted(OPERATORS))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[?(@.id == '%s')].email".formatted(id))
        .isEqualTo(email);

    colleague.signInAsOperator(email, PASSWORD);
    expectSignedIn(admin, id, true);
    // A support operator reads their own account and nobody else's.
    colleague.get("%s/me".formatted(OPERATORS)).expectStatus().isOk();
    colleague.get(OPERATORS).expectStatus().isForbidden();

    admin.post("%s/%s/revoke-sessions".formatted(OPERATORS, id), null).expectStatus().isNoContent();
    expectSignedIn(admin, id, false);
  }

  private static void expectSignedIn(ApiSession admin, String id, boolean signedIn) {
    admin
        .get("%s/%s".formatted(OPERATORS, id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.signedIn")
        .isEqualTo(signedIn);
  }
}

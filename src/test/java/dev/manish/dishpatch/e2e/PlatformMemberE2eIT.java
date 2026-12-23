package dev.manish.dishpatch.e2e;

import com.jayway.jsonpath.JsonPath;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An operator invites a new restaurant's first owner, who chooses a password and signs in; the
 * invitation is then no longer pending (KAN-157).
 */
class PlatformMemberE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_invitesFirstOwner_whoJoinsAndSignsIn() {
    String operatorEmail = newEmail();
    operators.saveAndFlush(
        new Operator(
            operatorEmail,
            passwordEncoder.encode(PASSWORD),
            TestData.fullName(),
            OperatorRole.ADMIN));
    Tenant tenant = newTenant();
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(operatorEmail, PASSWORD);
    String members = "/api/v1/platform/tenants/%s/members".formatted(tenant.getId());
    String ownerEmail = newEmail();
    String ownerPassword = TestData.password();

    operator
        .post(
            "%s/invitations".formatted(members),
            Map.of("email", ownerEmail, "name", TestData.fullName(), "role", "OWNER"))
        .expectStatus()
        .isCreated();

    String mail = Mailbox.text(mailbox().await("You're invited to join the team", ownerEmail));
    ApiSession owner = browser(tenant);
    owner
        .post(
            "/api/v1/auth/password/reset",
            Map.of("token", Mailbox.find(TOKEN_PARAM, mail), "password", ownerPassword))
        .expectStatus()
        .isNoContent();
    owner.signIn(ownerEmail, ownerPassword);
    owner
        .get("/api/v1/admin/users?invited=true")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(0);
    operator
        .get("%s?invited=false".formatted(members))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].email")
        .isEqualTo(ownerEmail);
  }

  @Test
  void resendingOneInvitationTooOften_isRefusedWith429() {
    String operatorEmail = newEmail();
    operators.saveAndFlush(
        new Operator(
            operatorEmail,
            passwordEncoder.encode(PASSWORD),
            TestData.fullName(),
            OperatorRole.ADMIN));
    Tenant tenant = newTenant();
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(operatorEmail, PASSWORD);
    String members = "/api/v1/platform/tenants/%s/members".formatted(tenant.getId());
    String invited =
        new String(
            operator
                .post(
                    "%s/invitations".formatted(members),
                    Map.of("email", newEmail(), "name", TestData.fullName(), "role", "OWNER"))
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody(),
            StandardCharsets.UTF_8);
    String userId = JsonPath.read(invited, "$.id");
    String resend = "%s/%s/invitation".formatted(members, userId);

    // Three resends an hour per invitation (KAN-252); the fourth is refused.
    for (int i = 0; i < 3; i++) {
      operator.post(resend, Map.of()).expectStatus().isOk();
    }
    operator
        .post(resend, Map.of())
        .expectStatus()
        .isEqualTo(429)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVITATION_RATE_LIMITED");
  }
}

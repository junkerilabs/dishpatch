package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An operator invites a new restaurant's first owner, who chooses a password and signs in; the
 * invitation is then no longer pending (KAN-157).
 */
class PlatformMemberE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_invitesFirstOwner_whoJoinsAndSignsIn() {
    String operatorEmail = "ops-" + UUID.randomUUID() + "@example.com";
    operators.saveAndFlush(new Operator(operatorEmail, passwordEncoder.encode(PASSWORD), "Olga"));
    Tenant tenant = newTenant();
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(operatorEmail, PASSWORD);
    String members = "/api/v1/platform/tenants/" + tenant.getId() + "/members";
    String ownerEmail = newEmail();

    operator
        .post(
            members + "/invitations", Map.of("email", ownerEmail, "name", "Oscar", "role", "OWNER"))
        .expectStatus()
        .isCreated();

    String mail = Mailbox.text(mailbox().await("You're invited to join the team", ownerEmail));
    ApiSession owner = browser(tenant);
    owner
        .post(
            "/api/v1/auth/password/reset",
            Map.of("token", Mailbox.find(TOKEN, mail), "password", "oscar's own passphrase"))
        .expectStatus()
        .isNoContent();
    owner.signIn(ownerEmail, "oscar's own passphrase");
    owner
        .get("/api/v1/admin/users?invited=true")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(0);
    operator
        .get(members + "?invited=false")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].email")
        .isEqualTo(ownerEmail);
  }
}

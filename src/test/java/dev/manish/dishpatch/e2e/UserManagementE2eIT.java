package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An owner invites a manager, who joins and signs in, over real HTTP (KAN-70). The manager can
 * invite staff but add no other manager (KAN-336).
 */
class UserManagementE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @Test
  void owner_invitesManager_whoChoosesPasswordAndSignsIn() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String invited = newEmail();
    String chosenPassword = TestData.password();

    final String id =
        owner
            .post(
                "/api/v1/admin/users/invitations",
                Map.of("email", invited, "name", "Nina", "role", "MANAGER"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();

    String mail = Mailbox.text(mailbox().await("You're invited to join the team", invited));
    ApiSession nina = browser(tenant);
    nina.post(
            "/api/v1/auth/password/reset",
            Map.of("token", Mailbox.find(TOKEN_PARAM, mail), "password", chosenPassword))
        .expectStatus()
        .isNoContent();
    nina.signIn(invited, chosenPassword);
    nina.get("/api/v1/admin/locations").expectStatus().isOk();
    invite(nina, "MANAGER")
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ROLE_CHANGE_NOT_ALLOWED");
    invite(nina, "STAFF").expectStatus().isCreated();

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/users/%s/status".formatted(id),
            Map.of("status", "DISABLED"),
            headers -> {})
        .expectStatus()
        .isOk();
    browser(tenant)
        .post("/api/v1/auth/login", Map.of("email", invited, "password", chosenPassword))
        .expectStatus()
        .isUnauthorized();
  }

  private static ResponseSpec invite(ApiSession caller, String role) {
    return caller.post(
        "/api/v1/admin/users/invitations",
        Map.of("email", newEmail(), "name", TestData.fullName(), "role", role));
  }
}

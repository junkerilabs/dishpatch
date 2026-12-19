package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

/**
 * The security audit log over real HTTP: sign-ins are recorded with the request's details and the
 * owner pages through them (KAN-176, paging from KAN-38).
 */
class AuditLogE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;
  private static final String AUDIT = "/api/v1/audit-events";

  @Test
  void owner_pagesTheSignInsOfTheRestaurant_withTheRequestDetails() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession customer = browser(tenant);
    customer
        .send(
            HttpMethod.POST,
            AUTH + "/login",
            Map.of("email", ownerEmail, "password", "not the password"),
            headers -> {
              headers.set(HttpHeaders.USER_AGENT, "AuditE2e/1.0");
              headers.set("X-Request-Id", "req-e2e-audit-1");
            })
        .expectStatus()
        .isUnauthorized();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);

    owner
        .get(AUDIT + "?action=SIGN_IN_FAILED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(1)
        .jsonPath("$.content[0].outcome")
        .isEqualTo("FAILURE")
        .jsonPath("$.content[0].userAgent")
        .isEqualTo("AuditE2e/1.0")
        .jsonPath("$.content[0].requestId")
        .isEqualTo("req-e2e-audit-1")
        .jsonPath("$.content[0].clientIp")
        .isNotEmpty();
    owner
        .get(AUDIT + "?size=1&page=1")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.size")
        .isEqualTo(1)
        .jsonPath("$.page.number")
        .isEqualTo(1)
        .jsonPath("$.page.totalElements")
        .isEqualTo(2)
        .jsonPath("$.content.length()")
        .isEqualTo(1);
  }

  @Test
  void customer_cannotReadTheAuditLog() {
    Tenant tenant = newTenant();
    String email = newEmail();
    ApiSession customer = browser(tenant);
    customer
        .post(AUTH + "/register", Map.of("email", email, "password", PASSWORD, "name", "Ana"))
        .expectStatus()
        .isAccepted();
    customer.signIn(email, PASSWORD);

    customer.get(AUDIT).expectStatus().isForbidden();
  }

  @Test
  void owner_seesOnlyTheirOwnRestaurantsEntries() {
    Tenant mine = newTenant();
    Tenant other = newTenant();
    String ownerEmail = newEmail();
    saveUser(mine, ownerEmail, Role.OWNER);
    String otherEmail = newEmail();
    saveUser(other, otherEmail, Role.OWNER);
    browser(other).signIn(otherEmail, PASSWORD);
    ApiSession owner = browser(mine);
    owner.signIn(ownerEmail, PASSWORD);

    owner
        .get(AUDIT)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(1);
  }
}

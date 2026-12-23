package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An operator opens a tenant, suspends it and brings it back; the storefront follows each change on
 * its next request (KAN-156).
 */
class PlatformTenantE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_opensSuspendsAndReactivatesTenant() {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.ADMIN));
    Tenant home = newTenant();
    ApiSession operator = browser(home);
    operator.signInAsOperator(email, PASSWORD);
    String slug = "e2e-%s".formatted(UUID.randomUUID().toString().substring(0, 8));

    String id =
        operator
            .post("/api/v1/platform/tenants", Map.of("slug", slug, "name", "Noodle Bar"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    ApiSession visitor = new ApiSession(client, slug);
    visitor.get("/api/v1/client-config").expectStatus().isOk();

    operator
        .send(
            HttpMethod.POST,
            "/api/v1/platform/tenants/%s/suspend".formatted(id),
            null,
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    visitor.get("/api/v1/client-config").expectStatus().isForbidden();

    operator
        .send(
            HttpMethod.POST,
            "/api/v1/platform/tenants/%s/reactivate".formatted(id),
            null,
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("ACTIVE");
    visitor.get("/api/v1/client-config").expectStatus().isOk();
  }
}

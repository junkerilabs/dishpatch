package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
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
    String email = "ops-" + UUID.randomUUID() + "@example.com";
    operators.saveAndFlush(new Operator(email, passwordEncoder.encode(PASSWORD), "Olga"));
    Tenant home = newTenant();
    ApiSession operator = browser(home);
    operator.signInAsOperator(email, PASSWORD);
    String slug = "e2e-" + UUID.randomUUID().toString().substring(0, 8);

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
            "/api/v1/platform/tenants/" + id + "/suspend",
            null,
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    visitor.get("/api/v1/client-config").expectStatus().isForbidden();

    operator
        .send(
            HttpMethod.POST,
            "/api/v1/platform/tenants/" + id + "/reactivate",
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

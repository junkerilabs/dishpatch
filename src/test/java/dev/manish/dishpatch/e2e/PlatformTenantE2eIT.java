package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * An operator opens a tenant, suspends it and brings it back; the storefront follows each change on
 * its next request (KAN-156). Once archived, nothing of it can be changed (KAN-276).
 */
class PlatformTenantE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private Clock clock;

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
    String domain = "%s.example.com".formatted(slug);
    operator
        .post("/api/v1/platform/tenants/%s/domains".formatted(id), Map.of("domain", domain))
        .expectStatus()
        .isCreated();
    operator
        .get("/api/v1/platform/tenants?q=%s".formatted(domain))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].id")
        .isEqualTo(id)
        .jsonPath("$.content[0].domain.name")
        .isEqualTo(domain)
        .jsonPath("$.content[0].domain.verified")
        .isEqualTo(false)
        .jsonPath("$.content[0].payoutsEnabled")
        .isEqualTo(false)
        .jsonPath("$.content[0].ordersLast30Days")
        .isEqualTo(0);
    // Other tests leave waiting restaurants behind, and the list starts with the longest wait.
    schemaOwner
        .jdbc()
        .sql("update tenant_domains set created_at = :longAgo where domain = :domain")
        .param("longAgo", OffsetDateTime.now(clock).minusDays(8000))
        .param("domain", domain)
        .update();
    operator
        .get("/api/v1/platform/tenants/waiting")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[?(@.id == '%s')].reasons[0].reason".formatted(id))
        .isEqualTo("DOMAIN_NOT_VERIFIED");
    operator.get("/api/v1/platform/tenants/%s/locations".formatted(id)).expectStatus().isOk();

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

    operator
        .send(
            HttpMethod.POST,
            "/api/v1/platform/tenants/%s/archive".formatted(id),
            null,
            headers -> headers.setIfMatch("\"2\""))
        .expectStatus()
        .isOk();
    operator
        .post(
            "/api/v1/platform/tenants/%s/domains".formatted(id),
            Map.of("domain", "late-%s".formatted(domain)))
        .expectStatus()
        .isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TENANT_ARCHIVED");
    operator.get("/api/v1/platform/tenants/%s".formatted(id)).expectStatus().isOk();
  }
}

package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

/**
 * An operator puts a location on a plan, and the restaurant's owner sees it, in the billing page
 * and as an operator's change in the audit log (KAN-162, KAN-154). Operators cannot sign in yet
 * (KAN-155), so the test issues an operator token directly.
 */
class BillingE2eIT extends ApiE2eTest {

  @Autowired private AccessTokenIssuer tokens;

  @Test
  void operator_putsLocationOnPlan_andOwnerSeesIt() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String location =
        owner
            .post(
                "/api/v1/admin/locations",
                Map.of(
                    "slug", "main",
                    "name", "Main",
                    "address",
                        Map.of(
                            "line1", "1 Main St",
                            "city", "Austin",
                            "region", "TX",
                            "postalCode", "78701",
                            "countryCode", "US"),
                    "phone", "+15125550123",
                    "timeZone", "America/Chicago",
                    "currency", "USD",
                    "orderPrefix", "M-"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    ApiSession operator = browser(tenant);
    String plan =
        operator
            .send(
                HttpMethod.POST,
                "/api/v1/platform/plans",
                Map.of(
                    "code",
                    "starter-%s".formatted(UUID.randomUUID().toString().substring(0, 6)),
                    "terms",
                    Map.of(
                        "name", "Starter", "price", "29.00", "currency", "USD", "trialDays", 14)),
                asOperator())
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();

    operator
        .send(
            HttpMethod.PUT,
            "/api/v1/platform/tenants/%s/locations/%s/billing".formatted(tenant.getId(), location),
            Map.of("planId", plan, "status", "TRIALING"),
            asOperator())
        .expectStatus()
        .isOk();

    owner
        .get("/api/v1/admin/billing")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].plan")
        .isEqualTo("Starter")
        .jsonPath("$.content[0].state.state")
        .isEqualTo("TRIAL");
    owner
        .get("/api/v1/audit-events?action=LOCATION_BILLING_CHANGED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].actorType")
        .isEqualTo("OPERATOR");
  }

  private Consumer<HttpHeaders> asOperator() {
    String token = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();
    return headers -> headers.setBearerAuth(token);
  }
}

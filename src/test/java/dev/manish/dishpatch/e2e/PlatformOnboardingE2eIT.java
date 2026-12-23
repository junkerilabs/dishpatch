package dev.manish.dishpatch.e2e;

import static org.mockito.BDDMockito.given;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * The golden platform scenario (KAN-165): an operator opens a restaurant, invites its owner, opens
 * a location and files it in a category, attaches and verifies a domain, and suspends and
 * reactivates the restaurant, while the owner and the storefront follow each step.
 */
class PlatformOnboardingE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @Autowired private OperatorRepository operators;
  @Autowired private TenantRepository tenants;
  @Autowired private PasswordEncoder passwordEncoder;

  @MockitoBean private DnsTxtRecords dns;

  @Test
  void operator_onboardsRestaurantFromScratch() {
    String operatorEmail = newEmail();
    operators.saveAndFlush(
        new Operator(
            operatorEmail,
            passwordEncoder.encode(PASSWORD),
            TestData.fullName(),
            OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());
    operator.signInAsOperator(operatorEmail, PASSWORD);

    String slug = "golden-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    String tenantId =
        body(operator
                .post("/api/v1/platform/tenants", Map.of("slug", slug, "name", "Golden Wok"))
                .expectStatus()
                .isCreated())
            .get("id")
            .toString();
    Tenant restaurant = tenants.findById(UUID.fromString(tenantId)).orElseThrow();
    String platform = "/api/v1/platform/tenants/%s".formatted(tenantId);

    String ownerEmail = newEmail();
    String ownerPassword = TestData.password();
    operator
        .post(
            "%s/members/invitations".formatted(platform),
            Map.of("email", ownerEmail, "name", TestData.fullName(), "role", "OWNER"))
        .expectStatus()
        .isCreated();
    String mail = Mailbox.text(mailbox().await("You're invited to join the team", ownerEmail));
    ApiSession owner = browser(restaurant);
    owner
        .post(
            "/api/v1/auth/password/reset",
            Map.of("token", Mailbox.find(TOKEN_PARAM, mail), "password", ownerPassword))
        .expectStatus()
        .isNoContent();
    owner.signIn(ownerEmail, ownerPassword);

    String location =
        body(operator
                .post(
                    "%s/locations".formatted(platform),
                    Map.of(
                        "slug", "riverside",
                        "name", "Riverside",
                        "address",
                            Map.of(
                                "line1", "5 River St",
                                "city", "Boston",
                                "region", "MA",
                                "postalCode", "02108",
                                "countryCode", "US"),
                        "phone", "+16175550125",
                        "timeZone", "America/New_York",
                        "currency", "USD",
                        "orderPrefix", "RS-"))
                .expectStatus()
                .isCreated())
            .get("id")
            .toString();
    owner
        .get("/api/v1/admin/locations")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].id")
        .isEqualTo(location);

    String category =
        body(operator
                .post(
                    "/api/v1/platform/location-categories",
                    Map.of("name", "Noodles %s".formatted(slug)))
                .expectStatus()
                .isCreated())
            .get("id")
            .toString();
    operator
        .send(
            HttpMethod.PUT,
            "%s/locations/%s/categories".formatted(platform, location),
            Map.of("categoryIds", List.of(category)),
            headers -> {})
        .expectStatus()
        .isOk();

    Map<?, ?> domain =
        body(
            operator
                .post(
                    "%s/domains".formatted(platform),
                    Map.of("domain", "order.%s.example.com".formatted(slug)))
                .expectStatus()
                .isCreated());
    Map<?, ?> record = (Map<?, ?>) domain.get("verificationRecord");
    given(dns.lookUp(record.get("name").toString()))
        .willReturn(List.of(record.get("value").toString()));
    operator
        .post("%s/domains/%s/verification".formatted(platform, domain.get("id")), null)
        .expectStatus()
        .isOk();

    ApiSession visitor = new ApiSession(client, slug);
    visitor.get("/api/v1/locations").expectStatus().isOk();
    operator
        .send(
            HttpMethod.POST,
            "%s/suspend".formatted(platform),
            null,
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    visitor.get("/api/v1/locations").expectStatus().isForbidden();
    owner.get("/api/v1/admin/locations").expectStatus().isForbidden();

    operator
        .send(
            HttpMethod.POST,
            "%s/reactivate".formatted(platform),
            null,
            headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isOk();
    visitor.get("/api/v1/locations").expectStatus().isOk();
    owner.get("/api/v1/admin/locations").expectStatus().isOk();
  }

  private static Map<?, ?> body(ResponseSpec response) {
    return response.expectBody(Map.class).returnResult().getResponseBody();
  }
}

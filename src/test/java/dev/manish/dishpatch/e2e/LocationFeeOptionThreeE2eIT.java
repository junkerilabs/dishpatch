package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestLocations;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** With its flag on, an operator may have the customer pay every fee (KAN-228). */
@TestPropertySource(properties = "dishpatch.location.fees.customer-pays-all-enabled=true")
class LocationFeeOptionThreeE2eIT extends ApiE2eTest {

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  @Test
  void operator_setsTheCustomerPayingEverything_andThePreviewOffersIt() {
    Tenant tenant = newTenant();
    UUID location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String path =
        "/api/v1/platform/tenants/%s/locations/%s/fees".formatted(tenant.getId(), location);

    operator()
        .get(path)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.previews.length()")
        .isEqualTo(3);
    operator()
        .send(
            HttpMethod.PUT,
            path,
            Map.of("feePayer", "CUSTOMER_ALL"),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.feePayer")
        .isEqualTo("CUSTOMER_ALL");
  }

  private ApiSession operator() {
    ApiSession session = browser(newTenant());
    session.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    session.useAccessToken(
        tokens.issueForOperator(UUID.randomUUID(), OperatorRole.BILLING.tokenRoles()).value());
    return session;
  }
}

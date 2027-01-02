package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestLocations;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Only a Dishpatch operator decides who pays a location's fees (KAN-221, KAN-228): the operator
 * sees a preview of each option and changes it, the change is audited, owners only read it, and the
 * customer paying every fee stays off while its flag is off.
 */
class LocationFeeE2eIT extends ApiE2eTest {

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private String operatorPath;
  private JdbcClient jdbc;

  @BeforeEach
  void createLocation() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    location = TestLocations.insert(jdbc, tenant.getId());
    operatorPath =
        "/api/v1/platform/tenants/%s/locations/%s/fees".formatted(tenant.getId(), location);
  }

  @Test
  void operator_seesThePreview_andChangesWhoPays_whichIsAudited() {
    operator()
        .get(operatorPath)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"")
        .expectBody()
        .jsonPath("$.feePayer")
        .isEqualTo("CUSTOMER_PLATFORM_FEE")
        .jsonPath("$.options[?(@.feePayer == 'CUSTOMER_SERVICE_FEE_AND_SURCHARGE')].available")
        .isEqualTo(List.of(false))
        .jsonPath("$.previews.length()")
        .isEqualTo(2)
        .jsonPath("$.previews[0].feePayer")
        .isEqualTo("RESTAURANT");

    change("\"0\"", "RESTAURANT")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.feePayer")
        .isEqualTo("RESTAURANT")
        .jsonPath("$.version")
        .isEqualTo(1);

    assertThat(
            jdbc.sql(
                    """
                    select target_id from audit_events
                     where tenant_id = :tenantId and action = 'LOCATION_FEE_PAYER_CHANGED'
                    """)
                .param("tenantId", tenant.getId())
                .query(String.class)
                .list())
        .containsExactly("%s:CUSTOMER_PLATFORM_FEE>RESTAURANT".formatted(location));
  }

  @Test
  void operator_seesEachChange_newestFirst_forThisLocationOnly() {
    UUID other = TestLocations.insert(jdbc, tenant.getId());
    String otherPath =
        "/api/v1/platform/tenants/%s/locations/%s/fees".formatted(tenant.getId(), other);
    change("\"0\"", "RESTAURANT").expectStatus().isOk();
    change("\"1\"", "CUSTOMER_PLATFORM_FEE").expectStatus().isOk();
    operator()
        .send(
            HttpMethod.PUT,
            otherPath,
            Map.of("feePayer", "RESTAURANT"),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();

    operator()
        .get(operatorPath + "/history")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(2)
        .jsonPath("$[0].from")
        .isEqualTo("RESTAURANT")
        .jsonPath("$[0].to")
        .isEqualTo("CUSTOMER_PLATFORM_FEE")
        .jsonPath("$[1].from")
        .isEqualTo("CUSTOMER_PLATFORM_FEE")
        .jsonPath("$[1].to")
        .isEqualTo("RESTAURANT")
        .jsonPath("$[0].changedBy")
        .exists()
        // These requests' operator has no account, so there is no name to give.
        .jsonPath("$[0].changedByName")
        .doesNotExist()
        .jsonPath("$[0].at")
        .exists();
    operator()
        .get(
            "/api/v1/platform/tenants/%s/locations/%s/fees/history"
                .formatted(tenant.getId(), UUID.randomUUID()))
        .expectStatus()
        .isNotFound();
  }

  @Test
  void staleVersion_andOptionThreeWhileItIsOff_areRefused() {
    change("\"7\"", "RESTAURANT").expectStatus().isEqualTo(412);
    change("\"0\"", "CUSTOMER_SERVICE_FEE_AND_SURCHARGE")
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_PAYER_NOT_AVAILABLE");
  }

  @Test
  void ownersReadIt_butNoStaffAccountCanChangeIt() {
    ApiSession owner = signedIn(Role.OWNER);
    ApiSession manager = signedIn(Role.MANAGER);
    String ownerPath = "/api/v1/locations/%s/fees".formatted(location);

    owner
        .get(ownerPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.feePayer")
        .isEqualTo("CUSTOMER_PLATFORM_FEE");
    manager.get(ownerPath).expectStatus().isForbidden();
    // A refused request clears the CSRF cookie, so each attempt starts from a fresh sign-in.
    for (Role role : List.of(Role.OWNER, Role.MANAGER, Role.STAFF)) {
      signedIn(role)
          .send(
              HttpMethod.PUT,
              operatorPath,
              Map.of("feePayer", "RESTAURANT"),
              headers -> headers.setIfMatch("\"0\""))
          .expectStatus()
          .isUnauthorized();
    }
    browser(tenant).get(operatorPath).expectStatus().isUnauthorized();
    browser(tenant).get(ownerPath).expectStatus().isUnauthorized();
    browser(tenant).get(operatorPath + "/history").expectStatus().isUnauthorized();
    owner.get(operatorPath + "/history").expectStatus().isUnauthorized();
  }

  private org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec change(
      String ifMatch, String feePayer) {
    return operator()
        .send(
            HttpMethod.PUT,
            operatorPath,
            Map.of("feePayer", feePayer),
            headers -> headers.setIfMatch(ifMatch));
  }

  private ApiSession signedIn(Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  /**
   * A new session for an operator. The CSRF cookie comes from a tenant route, which refuses an
   * operator token, and a change rotates it, so each request gets a session of its own.
   */
  private ApiSession operator() {
    ApiSession session = browser(newTenant());
    session.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    session.useAccessToken(
        tokens.issueForOperator(UUID.randomUUID(), OperatorRole.BILLING.tokenRoles()).value());
    return session;
  }
}

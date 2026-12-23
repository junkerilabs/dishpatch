package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestLocations;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Option 3, "customer pays service fee + credit card surcharge" (KAN-238), with its platform switch
 * on: an operator can set it only after recording the processor and card-network notice and after
 * the owner acknowledged the gap, never in a state that forbids surcharging, and the preview shows
 * it paid by credit and by debit card.
 */
@TestPropertySource(properties = "dishpatch.location.fees.credit-card-surcharge-enabled=true")
class LocationFeeOptionThreeE2eIT extends ApiE2eTest {

  private static final String OPTION_THREE = "CUSTOMER_SERVICE_FEE_AND_SURCHARGE";
  private static final String NOTICE = "2026-11-20";

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private String operatorPath;
  private String ownerPath;
  private JdbcClient jdbc;

  @BeforeEach
  void location() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    location = TestLocations.insert(jdbc, tenant.getId());
    operatorPath =
        "/api/v1/platform/tenants/%s/locations/%s/fees".formatted(tenant.getId(), location);
    ownerPath = "/api/v1/locations/%s/fees".formatted(location);
  }

  @Test
  void operator_setsOptionThree_onlyAfterTheNoticeAndTheOwnersAcknowledgement() {
    operator()
        .get(operatorPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.options[?(@.feePayer == '%s')].available".formatted(OPTION_THREE))
        .isEqualTo(List.of(false))
        .jsonPath("$.surcharge.allowedHere")
        .isEqualTo(true)
        .jsonPath("$.surcharge.creditCardRate")
        .value(rate -> assertThat(new BigDecimal(rate.toString())).isEqualByComparingTo("0.029"));
    change("\"0\"", OPTION_THREE, null)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FEE_PAYER_NOT_AVAILABLE");

    change("\"0\"", "CUSTOMER_PLATFORM_FEE", NOTICE)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.surcharge.noticeCompletedOn")
        .isEqualTo(NOTICE);
    change("\"1\"", OPTION_THREE, NOTICE).expectStatus().isEqualTo(422);

    ApiSession owner = signedIn(Role.OWNER);
    owner
        .get(ownerPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.surchargeGap[0].card")
        .isEqualTo("CREDIT")
        .jsonPath("$.surchargeGap[0].creditCardSurcharge")
        .isEqualTo("1.16")
        .jsonPath("$.surchargeGap[0].restaurantKeeps")
        .isEqualTo("39.64")
        .jsonPath("$.surchargeGap[1].card")
        .isEqualTo("DEBIT")
        .jsonPath("$.surchargeGap[1].creditCardSurcharge")
        .isEqualTo("0.00")
        .jsonPath("$.surchargeGap[1].restaurantKeeps")
        .isEqualTo("38.51");
    owner
        .post(ownerPath + "/surcharge-acknowledgement", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.surcharge.acknowledgedAt")
        .exists();

    change("\"2\"", OPTION_THREE, NOTICE)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.feePayer")
        .isEqualTo(OPTION_THREE)
        .jsonPath("$.previews[?(@.feePayer == '%s')].card".formatted(OPTION_THREE))
        .isEqualTo(List.of("CREDIT", "DEBIT"))
        .jsonPath("$.previews[?(@.card == 'CREDIT')].customerPays")
        .isEqualTo(List.of("42.16"));
    assertThat(
            jdbc.sql(
                    """
                    select action from audit_events
                     where tenant_id = :tenantId and action like :prefix
                    """)
                .param("tenantId", tenant.getId())
                .param("prefix", "LOCATION_%")
                .query(String.class)
                .list())
        .contains(
            "LOCATION_SURCHARGE_NOTICE_RECORDED",
            "LOCATION_SURCHARGE_GAP_ACKNOWLEDGED",
            "LOCATION_FEE_PAYER_CHANGED");
  }

  @Test
  void optionThree_isRefusedInMassachusetts_evenWithNoticeAndAcknowledgement() {
    jdbc.sql("update locations set region = :region where id = :id")
        .param("region", "MA")
        .param("id", location)
        .update();
    change("\"0\"", "CUSTOMER_PLATFORM_FEE", NOTICE).expectStatus().isOk();
    signedIn(Role.OWNER)
        .post(ownerPath + "/surcharge-acknowledgement", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.surcharge.allowedHere")
        .isEqualTo(false);

    change("\"2\"", OPTION_THREE, NOTICE)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.detail")
        .value(detail -> assertThat(detail.toString()).contains("state"));
  }

  @Test
  void onlyTheOwnerAcknowledges_andNoStaffAccountSetsTheFeePayer() {
    signedIn(Role.MANAGER)
        .post(ownerPath + "/surcharge-acknowledgement", null)
        .expectStatus()
        .isForbidden();
    browser(tenant)
        .post(ownerPath + "/surcharge-acknowledgement", null)
        .expectStatus()
        .isUnauthorized();
    signedIn(Role.OWNER)
        .send(
            HttpMethod.PUT,
            operatorPath,
            Map.of("feePayer", OPTION_THREE),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isUnauthorized();
  }

  private ResponseSpec change(String ifMatch, String feePayer, String notice) {
    Map<String, Object> body = new HashMap<>();
    body.put("feePayer", feePayer);
    if (notice != null) {
      body.put("surchargeNoticeCompletedOn", notice);
    }
    return operator()
        .send(HttpMethod.PUT, operatorPath, body, headers -> headers.setIfMatch(ifMatch));
  }

  private ApiSession signedIn(Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private ApiSession operator() {
    ApiSession session = browser(newTenant());
    session.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    session.useAccessToken(
        tokens.issueForOperator(UUID.randomUUID(), OperatorRole.BILLING.tokenRoles()).value());
    return session;
  }
}

package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Each location's plan and billing state, set by operators and seen by staff (KAN-162). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LocationBillingIT {

  private static final String LOCATION =
      """
      {"slug": "%s", "name": "Main",
       "address": {"line1": "1 Main St", "city": "Austin", "region": "TX",
                   "postalCode": "78701", "countryCode": "US"},
       "phone": "+15125550123", "timeZone": "America/Chicago",
       "currency": "USD", "orderPrefix": "M-"}
      """;
  private static final String PLAN =
      """
      {"code": "%s",
       "terms": {"name": "%s", "price": "29", "currency": "USD", "trialDays": %d}}
      """;
  private static final String TRIAL_ENDING =
      """
      {"planId": "%s", "status": "TRIALING", "trialEndsAt": "%s"}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private OperatorRepository operators;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private Tenant tenant;
  private String location;
  private String trialPlan;
  private String paidPlan;

  @BeforeEach
  void setUp() throws Exception {
    tenant = tenants.save(new Tenant("bill-%s".formatted(UUID.randomUUID()), "Billing"));
    location = createLocation("main");
    trialPlan = createPlan("Trial plan", 14);
    paidPlan = createPlan("Paid plan", 0);
  }

  @Test
  void operator_startsTrial_endingAfterThePlansTrialDays() throws Exception {
    Instant before = Instant.now();

    String body =
        asOperator(put(billing()).content(change(trialPlan, "TRIALING", null, "Signed up")))
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(jsonPath("$.planName").value("Trial plan"))
            .andExpect(jsonPath("$.status").value("TRIALING"))
            .andExpect(jsonPath("$.state.state").value("TRIAL"))
            .andExpect(jsonPath("$.state.daysLeft").value(14))
            .andExpect(jsonPath("$.history.length()").value(1))
            .andExpect(jsonPath("$.history[0].toPlan").value("Trial plan"))
            .andExpect(jsonPath("$.history[0].fromStatus").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();

    Instant trialEnds = Instant.parse(json.readTree(body).get("trialEndsAt").asString());
    assertThat(trialEnds)
        .isBetween(before.plus(Duration.ofDays(14)), Instant.now().plus(Duration.ofDays(14)));
    assertThat(auditActions()).containsExactly("LOCATION_BILLING_CHANGED");
  }

  @Test
  void operator_movesToPaidPlan_andHistoryShowsBothChanges() throws Exception {
    asOperator(put(billing()).content(change(trialPlan, "TRIALING", null, null)));
    String paidThrough = Instant.now().plus(Duration.ofDays(30)).toString();

    asOperator(put(billing()).content(change(paidPlan, "ACTIVE", paidThrough, "Paid by card")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state.state").value("ACTIVE"))
        .andExpect(jsonPath("$.history.length()").value(2))
        .andExpect(jsonPath("$.history[0].fromStatus").value("TRIALING"))
        .andExpect(jsonPath("$.history[0].fromPlan").value("Trial plan"))
        .andExpect(jsonPath("$.history[0].toPlan").value("Paid plan"))
        .andExpect(jsonPath("$.history[0].note").value("Paid by card"))
        // The operator of these requests has no account any more.
        .andExpect(jsonPath("$.history[0].by").doesNotExist());

    asOperator(get(billing()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.paidThrough").exists());
  }

  @Test
  void history_namesTheOperatorWhoMadeTheChange() throws Exception {
    Operator operator =
        operators.saveAndFlush(
            new Operator(TestData.email(), "{noop}x", TestData.fullName(), OperatorRole.BILLING));
    String token =
        tokens.issueForOperator(operator.getId(), List.of("OPERATOR", "OPERATOR_ADMIN")).value();
    try {
      mvc.perform(
              put(billing())
                  .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(change(trialPlan, "TRIALING", null, null)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.history[0].by").value(operator.getName()));
    } finally {
      schemaOwner
          .jdbc()
          .sql("delete from platform_operators where id = :id")
          .param("id", operator.getId())
          .update();
    }
  }

  @Test
  void operator_readsLocationWithoutBilling() throws Exception {
    asOperator(get(billing()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state.state").value("NONE"))
        .andExpect(jsonPath("$.planId").doesNotExist())
        .andExpect(jsonPath("$.history.length()").value(0));
  }

  @Test
  void change_toPlanNoLongerOffered_isRefusedUnlessLocationIsOnIt() throws Exception {
    asOperator(put(billing()).content(change(paidPlan, "ACTIVE", null, null)))
        .andExpect(status().isOk());
    JdbcClient.create(dataSource)
        .sql("update plans set active = false where id in (?, ?)")
        .params(UUID.fromString(trialPlan), UUID.fromString(paidPlan))
        .update();

    asOperator(put(billing()).content(change(paidPlan, "PAST_DUE", null, null)))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.state.warning").value(org.hamcrest.Matchers.containsString("overdue")));
    asOperator(put(billing()).content(change(trialPlan, "TRIALING", null, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PLAN_NOT_AVAILABLE"));
    asOperator(put(billing()).content(change(UUID.randomUUID().toString(), "ACTIVE", null, null)))
        .andExpect(status().isUnprocessableContent());
  }

  @Test
  void change_firstBillingOnPlanNoLongerOffered_isRefused() throws Exception {
    JdbcClient.create(dataSource)
        .sql("update plans set active = false where id = ?")
        .param(UUID.fromString(paidPlan))
        .update();

    asOperator(put(billing()).content(change(paidPlan, "ACTIVE", null, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PLAN_NOT_AVAILABLE"));
  }

  @Test
  void trial_withChosenEndOrOnPlanWithoutTrialDays_keepsWhatTheOperatorSent() throws Exception {
    Instant chosenEnd = Instant.now().plus(Duration.ofDays(3)).truncatedTo(ChronoUnit.SECONDS);

    String body =
        asOperator(
                put(billing())
                    .content(
                        """
                        {"planId": "%s", "status": "TRIALING", "trialEndsAt": "%s"}\
                        """
                            .formatted(trialPlan, chosenEnd)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(trialEndsAt(body)).isEqualTo(chosenEnd);
    asOperator(put(billing()).content(change(paidPlan, "TRIALING", null, null)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.trialEndsAt").doesNotExist());
  }

  @Test
  void trial_savedAgainWithoutAnEnd_keepsTheEndItHad() throws Exception {
    Instant firstEnd = trialEndsAt(trialChange());

    Instant secondEnd = trialEndsAt(trialChange());

    assertThat(secondEnd).isEqualTo(firstEnd);
  }

  @Test
  void unknownLocationOrTenant_isNotFound() throws Exception {
    asOperator(get(billing(tenant.getId(), UUID.randomUUID().toString())))
        .andExpect(status().isNotFound());
    asOperator(get(billing(UUID.randomUUID(), location))).andExpect(status().isNotFound());
  }

  @Test
  void change_withoutPlanOrWithLongNote_failsValidation() throws Exception {
    asOperator(put(billing()).content("{\"status\": \"ACTIVE\"}"))
        .andExpect(status().isBadRequest());
    asOperator(put(billing()).content(change(paidPlan, "ACTIVE", null, "x".repeat(501))))
        .andExpect(status().isBadRequest());
  }

  @Test
  void manager_seesEachLocationsPlanAndWarning() throws Exception {
    String expired = Instant.now().minus(Duration.ofDays(1)).toString();
    asOperator(put(billing()).content(TRIAL_ENDING.formatted(trialPlan, expired)))
        .andExpect(status().isOk());

    asManagerOf(location, get("/api/v1/admin/billing"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].name").value("Main"))
        .andExpect(jsonPath("$.content[0].plan").value("Trial plan"))
        .andExpect(jsonPath("$.content[0].state.state").value("TRIAL_EXPIRED"))
        .andExpect(jsonPath("$.content[0].state.warning").exists());
  }

  @Test
  void manager_seesLocationsWithoutBilling() throws Exception {
    asManagerOf(location, get("/api/v1/admin/billing"))
        .andExpect(jsonPath("$.content[0].plan").doesNotExist())
        .andExpect(jsonPath("$.content[0].state.state").value("NONE"));
  }

  @Test
  void manager_seesOnlyTheirOwnLocations_andOwnersEveryOne() throws Exception {
    String other = createLocation("other");

    asManagerOf(other, get("/api/v1/admin/billing"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].locationId").value(other));
    asStaff("MANAGER", get("/api/v1/admin/billing"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content").isEmpty());
    asStaff("OWNER", get("/api/v1/admin/billing"))
        .andExpect(jsonPath("$.content.length()").value(2));
  }

  private String billing() {
    return billing(tenant.getId(), location);
  }

  private static String billing(UUID tenantId, String locationId) {
    return "/api/v1/platform/tenants/%s/locations/%s/billing".formatted(tenantId, locationId);
  }

  private String trialChange() throws Exception {
    return asOperator(put(billing()).content(change(trialPlan, "TRIALING", null, null)))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private Instant trialEndsAt(String body) {
    return Instant.parse(json.readTree(body).get("trialEndsAt").asString());
  }

  private static String change(String plan, String status, String paidThrough, String note) {
    StringBuilder body =
        new StringBuilder("{\"planId\": \"")
            .append(plan)
            .append("\", \"status\": \"")
            .append(status)
            .append('"');
    if (paidThrough != null) {
      body.append(", \"paidThrough\": \"").append(paidThrough).append('"');
    }
    if (note != null) {
      body.append(", \"note\": \"").append(note).append('"');
    }
    return body.append('}').toString();
  }

  private String createPlan(String name, int trialDays) throws Exception {
    String code = "plan-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    String body =
        asOperator(post("/api/v1/platform/plans").content(PLAN.formatted(code, name, trialDays)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private String createLocation(String slug) throws Exception {
    String body =
        asStaff("OWNER", post("/api/v1/admin/locations").content(LOCATION.formatted(slug)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_ADMIN")).value();
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON));
  }

  private ResultActions asStaff(String role, MockHttpServletRequestBuilder request)
      throws Exception {
    return perform(role, UUID.randomUUID(), request);
  }

  /** A manager who works at the location. */
  private ResultActions asManagerOf(String locationId, MockHttpServletRequestBuilder request)
      throws Exception {
    UUID userId =
        TestStaff.assignedTo(
            JdbcClient.create(dataSource), tenant.getId(), UUID.fromString(locationId));
    return perform("MANAGER", userId, request);
  }

  private ResultActions perform(String role, UUID userId, MockHttpServletRequestBuilder request)
      throws Exception {
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, userId, tenant.getId(), List.of(role), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private List<String> auditActions() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'location'
             and target_id = :id and action like 'LOCATION_BILLING%'
            """)
        .param("id", location)
        .query(String.class)
        .list();
  }
}

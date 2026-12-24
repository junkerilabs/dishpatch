package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Operators read and export what was done across restaurants and on the platform (KAN-163). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class ActivityLogIT {

  private static final String LOG = ActivityLogController.PATH;
  private static final String TENANTS = PlatformTenantController.PATH;

  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private Clock clock;

  private Operator admin;
  private String restaurant;
  private UUID tenantId;

  /** One restaurant, renamed and branded, so it has events in both logs. */
  @BeforeEach
  void openRestaurant() throws Exception {
    admin = operator(OperatorRole.ADMIN);
    restaurant = "Bistro %s".formatted(TestData.hex(10));
    JsonNode created =
        body(
            act(post(TENANTS)
                    .content(
                        """
                        {"slug": "a-%s", "name": "Old Bistro"}
                        """
                            .formatted(TestData.hex(12))))
                .andExpect(status().isCreated()));
    tenantId = UUID.fromString(created.get("id").asString());
    act(put("%s/%s".formatted(TENANTS, tenantId))
            .header(HttpHeaders.IF_MATCH, "\"0\"")
            .content("{\"name\": \"%s\"}".formatted(restaurant)))
        .andExpect(status().isOk());
    act(put("%s/%s/branding".formatted(TENANTS, tenantId))
            .header(HttpHeaders.IF_MATCH, "\"1\"")
            .content("{\"brandColor\": \"#C0392B\"}"))
        .andExpect(status().isOk());
  }

  @Test
  void list_showsBothLogsAsOne_newestFirstWithNames() throws Exception {
    act(get(LOG).param("tenantId", tenantId.toString()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(3))
        // From the restaurant's own log.
        .andExpect(jsonPath("$.content[0].action").value("TENANT_BRANDING_CHANGED"))
        .andExpect(jsonPath("$.content[0].tenantName").value(restaurant))
        .andExpect(jsonPath("$.content[0].actorType").value("OPERATOR"))
        .andExpect(jsonPath("$.content[0].actorName").value(admin.getName()))
        // From the platform's log.
        .andExpect(jsonPath("$.content[1].action").value("TENANT_RENAMED"))
        .andExpect(jsonPath("$.content[1].tenantName").value(restaurant))
        .andExpect(jsonPath("$.content[1].actorId").value(admin.getId().toString()))
        .andExpect(
            jsonPath("$.content[1].detail").value("Name: Old Bistro to %s".formatted(restaurant)))
        .andExpect(jsonPath("$.content[2].action").value("TENANT_CREATED"))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
  }

  @Test
  void eventFromBeforeDetailsWereKept_isShownWithoutOne() throws Exception {
    // As the code before this change wrote it: no tenant and no detail, only the target.
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into platform_audit_events (id, actor_id, action, outcome, target_type, target_id)
            values (?, ?, 'TENANT_REACTIVATED', 'SUCCESS', 'tenant', ?)
            """)
        .params(UUID.randomUUID(), admin.getId(), tenantId.toString())
        .update();

    act(get(LOG).param("tenantId", tenantId.toString()).param("action", "TENANT_REACTIVATED"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].tenantName").value(restaurant))
        .andExpect(jsonPath("$.content[0].detail").doesNotExist());
  }

  @Test
  void list_pagesByCursor() throws Exception {
    JsonNode first = body(act(get(LOG).param("tenantId", tenantId.toString()).param("size", "2")));
    assertThat(first.get("content").size()).isEqualTo(2);

    act(get(LOG)
            .param("tenantId", tenantId.toString())
            .param("size", "2")
            .param("cursor", first.get("nextCursor").asString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].action").value("TENANT_CREATED"))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    act(get(LOG).param("cursor", "not-a-cursor"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void list_filtersByPersonKindActionAndTime() throws Exception {
    expectCount(3, "actorId", admin.getId().toString());
    expectCount(0, "actorId", UUID.randomUUID().toString());
    expectCount(3, "tenantId", tenantId.toString(), "actorType", "OPERATOR");
    expectCount(0, "tenantId", tenantId.toString(), "actorType", "USER");
    expectCount(1, "tenantId", tenantId.toString(), "action", "TENANT_CREATED");
    Instant now = clock.instant();
    expectCount(
        3, "tenantId", tenantId.toString(), "from", now.minus(Duration.ofHours(1)).toString());
    expectCount(0, "tenantId", tenantId.toString(), "from", now.plusSeconds(60).toString());
    expectCount(
        0, "tenantId", tenantId.toString(), "to", now.minus(Duration.ofHours(1)).toString());
  }

  @Test
  void search_findsTextInTheRestaurantsNameAndInTheDetail() throws Exception {
    expectCount(3, "q", restaurant.toUpperCase());
    String reason = "Unpaid 100%% since %s".formatted(TestData.hex(8));
    suspend("{\"reason\": \"%s\"}".formatted(reason));

    act(get(LOG).param("q", reason))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].action").value("TENANT_SUSPENDED"))
        .andExpect(jsonPath("$.content[0].detail").value("Reason: %s".formatted(reason)));
    // A percent sign is text, not a wildcard.
    expectCount(0, "q", "%%%s".formatted(TestData.hex(12)));
  }

  /** A fee that starts at once shows the fee it replaced, not itself. */
  @Test
  void newFee_showsTheOneItReplaces() throws Exception {
    // No other test sets fees in this currency.
    String tier =
        "{\"currency\": \"PLN\", \"foodSubtotalFrom\": \"0.00\", \"dishpatchFee\": \"%s\"}";
    String path = "/api/v1/platform/fees/tiers";
    act(post(path).content(tier.formatted("1.00"))).andExpect(status().isCreated());
    act(post(path).content(tier.formatted("0.50"))).andExpect(status().isCreated());

    act(get(LOG)
            .param("actorId", admin.getId().toString())
            .param("action", "PLATFORM_FEE_TIER_ADDED"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.content[0].detail")
                .value(startsWith("Fee on orders from 0.00 PLN: 1.00 PLN to 0.50 PLN; Starts ")))
        .andExpect(
            jsonPath("$.content[1].detail")
                .value(startsWith("Fee on orders from 0.00 PLN: none to 1.00 PLN; Starts ")));
  }

  @Test
  void suspend_withoutReason_stillWorksAndBlankOneIsRefused() throws Exception {
    act(post("%s/%s/suspend".formatted(TENANTS, tenantId))
            .header(HttpHeaders.IF_MATCH, "\"2\"")
            .content("{\"reason\": \" \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract());
    suspend("");

    act(get(LOG).param("tenantId", tenantId.toString()).param("action", "TENANT_SUSPENDED"))
        .andExpect(jsonPath("$.content[0].detail").doesNotExist());
  }

  /** What a scheduled job publishes, on a thread of its own: in a restaurant and outside any. */
  @Test
  void changeTheSystemMakes_isShownAsSystem() throws Exception {
    AuditEvent change =
        new AuditEvent("FEE_STARTED", AuditEvent.Outcome.SUCCESS, null, "location", "1")
            .withDetail("Service fee: 1.00 to 0.50 USD");
    CompletableFuture.runAsync(() -> publishIn(tenantId, change))
        .thenRunAsync(() -> events.publishEvent(change.forTenant(tenantId)))
        .join();

    act(get(LOG).param("tenantId", tenantId.toString()).param("actorType", "SYSTEM"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.content[0].actorName").value("System"))
        .andExpect(jsonPath("$.content[0].actorId").doesNotExist())
        .andExpect(jsonPath("$.content[1].actorName").value("System"));
  }

  @Test
  void changeToPerson_namesThemWithoutKeepingTheNameInTheLog() throws Exception {
    String name = TestData.fullName();
    act(post("/api/v1/platform/operators")
            .content(
                """
                {"email": "%s", "name": "%s", "role": "BILLING"}
                """
                    .formatted(TestData.email(), name)))
        .andExpect(status().isCreated());

    act(get(LOG).param("actorId", admin.getId().toString()).param("action", "OPERATOR_CREATED"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content[0].targetName").value(name))
        .andExpect(jsonPath("$.content[0].detail").value("Role: BILLING"));
  }

  @Test
  void export_holdsTheFilteredEventsAndIsItselfRecorded() throws Exception {
    MvcResult started =
        act(get("%s/export".formatted(LOG)).param("tenantId", tenantId.toString())).andReturn();
    String csv =
        mvc.perform(asyncDispatch(started))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // The header, the three events before it, and the export itself.
    assertThat(csv.lines()).hasSize(5);
    assertThat(csv)
        .startsWith("Date,Done by,Kind,Restaurant,Action,Outcome,Detail,")
        .contains(
            "%s,OPERATOR,%s,TENANT_RENAMED,SUCCESS,Name: Old Bistro to %s,"
                .formatted(admin.getName(), restaurant, restaurant))
        .doesNotContain("Cut off");
    act(get(LOG).param("tenantId", tenantId.toString()).param("action", "ACTIVITY_LOG_EXPORTED"))
        .andExpect(jsonPath("$.content[0].actorName").value(admin.getName()))
        .andExpect(jsonPath("$.content[0].detail").value("Everything"));
  }

  @Test
  void export_needsAdministratorWithFreshCode_whileEveryOperatorReads() throws Exception {
    String export = "%s/export".formatted(LOG);
    act(get(export), admin, Duration.ofMinutes(6))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));

    Operator support = operator(OperatorRole.SUPPORT);
    act(get(export), support, Duration.ZERO).andExpect(status().isForbidden());
    act(get(LOG), support, Duration.ofHours(1)).andExpect(status().isOk());
  }

  @SuppressWarnings("try")
  private void publishIn(UUID tenant, AuditEvent event) {
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      events.publishEvent(event);
    }
  }

  private void suspend(String content) throws Exception {
    act(post("%s/%s/suspend".formatted(TENANTS, tenantId))
            .header(HttpHeaders.IF_MATCH, "\"2\"")
            .content(content))
        .andExpect(status().isOk());
  }

  private void expectCount(int count, String... params) throws Exception {
    MockHttpServletRequestBuilder request = get(LOG);
    for (int i = 0; i < params.length; i += 2) {
      request.param(params[i], params[i + 1]);
    }
    act(request).andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(count));
  }

  private ResultActions act(MockHttpServletRequestBuilder request) throws Exception {
    return act(request, admin, Duration.ZERO);
  }

  private ResultActions act(
      MockHttpServletRequestBuilder request, Operator caller, Duration sinceCode) throws Exception {
    List<String> roles = caller.getRole().tokenRoles();
    String token =
        tokens.issueForOperator(caller.getId(), roles, Instant.now().minus(sinceCode)).value();
    return mvc.perform(
        request
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)));
  }

  private JsonNode body(ResultActions response) throws Exception {
    return json.readTree(response.andReturn().getResponse().getContentAsString());
  }

  private Operator operator(OperatorRole role) {
    return operators.saveAndFlush(
        new Operator(
            TestData.email(),
            passwordEncoder.encode(TestData.password()),
            TestData.fullName(),
            role));
  }
}

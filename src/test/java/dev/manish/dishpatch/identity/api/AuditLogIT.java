package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** The security audit log, written through the whole filter chain against Postgres (KAN-176). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class AuditLogIT {

  private static final String BROWSER = "AuditTest/1.0";

  private final String email = TestData.email();
  private final String ownerEmail = TestData.email();
  private final String password = TestData.password();
  private final String wrongPassword = TestData.password();
  private final String clientIp = TestData.ipv4();

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private ApplicationEventPublisher events;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private JdbcClient jdbc;
  private String slug;
  private UUID tenantId;

  @BeforeEach
  void setUp() {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
    jdbc = JdbcClient.create(dataSource);
    useNewTenant();
  }

  @Test
  void signIn_recordsSuccessAndFailure_withTheRequestDetails() throws Exception {
    User ana = saveUser(email, Role.CUSTOMER);

    login(email.toUpperCase(Locale.ROOT) + " ", wrongPassword, "req-audit-0001")
        .andExpect(status().isUnauthorized());
    login(email, password, "req-audit-0002").andExpect(status().isOk());

    assertThat(rows())
        .containsExactly(
            Map.of(
                "action", "SIGN_IN_FAILED",
                "outcome", "FAILURE",
                "actor", "",
                "target", "email:" + email,
                "ip", clientIp,
                "agent", BROWSER,
                "request", "req-audit-0001"),
            Map.of(
                "action",
                "SIGN_IN_SUCCEEDED",
                "outcome",
                "SUCCESS",
                "actor",
                ana.getId().toString(),
                "target",
                "user:" + ana.getId(),
                "ip",
                clientIp,
                "agent",
                BROWSER,
                "request",
                "req-audit-0002"));
  }

  @Test
  void lockout_recordsTheLockAndTheRefusedSignIn() throws Exception {
    saveUser(email, Role.CUSTOMER);

    for (int i = 0; i < 5; i++) {
      login(email, wrongPassword, null).andExpect(status().isUnauthorized());
    }
    login(email, password, null).andExpect(status().isUnauthorized());
    // A wrong password during the lock is checked like any other and recorded as a failure, but it
    // starts no new lock (KAN-239).
    login(email, wrongPassword, null).andExpect(status().isUnauthorized());

    assertThat(actions())
        .containsExactly(
            "SIGN_IN_FAILED",
            "SIGN_IN_FAILED",
            "SIGN_IN_FAILED",
            "SIGN_IN_FAILED",
            "SIGN_IN_FAILED",
            "ACCOUNT_LOCKED",
            "SIGN_IN_WHILE_LOCKED",
            "SIGN_IN_FAILED");
  }

  @Test
  void passwordChange_isRecordedWithTheUserAsActor() throws Exception {
    User ana = saveUser(email, Role.CUSTOMER);
    String token = accessToken(login(email, password, null).andReturn());

    mvc.perform(
            post("/api/v1/auth/password/change")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of("currentPassword", password, "newPassword", TestData.password()))))
        .andExpect(status().isOk());

    assertThat(rows())
        .filteredOn(row -> row.get("action").equals("PASSWORD_CHANGED"))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("actor")).isEqualTo(ana.getId().toString());
          assertThat(row.get("target")).isEqualTo("user:" + ana.getId());
        });
  }

  @Test
  void roleChanges_andDisabling_areRecorded() {
    User ana = saveUser(email, Role.CUSTOMER);

    inTransaction(() -> {
      User user = users.findById(ana.getId()).orElseThrow();
      user.grant(Role.MANAGER);
      user.revoke(Role.CUSTOMER);
      user.disable();
      return users.save(user);
    });

    assertThat(rows())
        .extracting(row -> row.get("action") + " " + row.get("target"))
        .containsExactlyInAnyOrder(
            "ROLE_GRANTED user_role:" + ana.getId() + ":MANAGER",
            "ROLE_REVOKED user_role:" + ana.getId() + ":CUSTOMER",
            "USER_DISABLED user:" + ana.getId());
  }

  @Test
  void reusedRefreshToken_isRecorded() throws Exception {
    User ana = saveUser(email, Role.CUSTOMER);
    Cookie stolen = refreshCookie(login(email, password, null).andReturn());
    refresh(stolen).andExpect(status().isOk());
    jdbc.sql(
            "update refresh_tokens set used_at = used_at - interval '1 minute' where token_hash ="
                + " ?")
        .param(sha256(stolen.getValue()))
        .update();

    refresh(stolen).andExpect(status().isUnauthorized());

    assertThat(rows())
        .filteredOn(row -> row.get("action").equals("REFRESH_TOKEN_REUSED"))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("outcome")).isEqualTo("DENIED");
          assertThat(row.get("target")).isEqualTo("user:" + ana.getId());
        });
  }

  @Test
  void signedInCallerRefused_isRecorded_anonymousCallerIsNot() throws Exception {
    User ana = saveUser(email, Role.CUSTOMER);
    String token = accessToken(login(email, password, null).andReturn());

    mvc.perform(get("/api/v1/audit-events").header("X-Tenant", slug))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            get("/api/v1/audit-events")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isForbidden());

    assertThat(rows())
        .filteredOn(row -> row.get("action").equals("ACCESS_DENIED"))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("outcome")).isEqualTo("DENIED");
          assertThat(row.get("actor")).isEqualTo(ana.getId().toString());
          assertThat(row.get("target")).startsWith("method:AuditController.listAuditEvents");
        });
  }

  @Test
  void owner_pagesTheTenantsLog_newestFirst_andFiltersByAction() throws Exception {
    saveUser(ownerEmail, Role.OWNER);
    login(ownerEmail, wrongPassword, null).andExpect(status().isUnauthorized());
    String token = accessToken(login(ownerEmail, password, null).andReturn());

    mvc.perform(
            get("/api/v1/audit-events")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].action").value("SIGN_IN_SUCCEEDED"))
        .andExpect(jsonPath("$.content[0].actorType").value("USER"))
        .andExpect(jsonPath("$.content[1].action").value("SIGN_IN_FAILED"))
        .andExpect(jsonPath("$.content[1].targetId").value(ownerEmail));

    mvc.perform(
            get("/api/v1/audit-events")
                .param("action", "SIGN_IN_FAILED")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(1));
  }

  /** The owner's list keeps its two kinds of actor: what a scheduled job did has neither. */
  @Test
  void changeTheSystemMakes_hasNoActorForTheOwner() throws Exception {
    AuditEvent change =
        new AuditEvent("FEE_STARTED", AuditEvent.Outcome.SUCCESS, null, "location", "1");
    CompletableFuture.runAsync(
            () -> {
              try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
                events.publishEvent(change);
              }
            })
        .join();
    saveUser(ownerEmail, Role.OWNER);
    String token = accessToken(login(ownerEmail, password, null).andReturn());

    mvc.perform(
            get("/api/v1/audit-events")
                .param("action", "FEE_STARTED")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer %s".formatted(token)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.page.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].actorType").doesNotExist())
        .andExpect(jsonPath("$.content[0].actorId").doesNotExist());
  }

  @Test
  void owner_seesNothingFromAnotherTenant() throws Exception {
    saveUser(email, Role.CUSTOMER);
    login(email, wrongPassword, null).andExpect(status().isUnauthorized());
    useNewTenant();
    saveUser(ownerEmail, Role.OWNER);
    String token = accessToken(login(ownerEmail, password, null).andReturn());

    mvc.perform(
            get("/api/v1/audit-events")
                .param("action", "SIGN_IN_FAILED")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(0));
  }

  /**
   * The application's login has no right to change audit rows (KAN-209); the triggers that stop the
   * schema owner are checked in RuntimeLoginIT.
   */
  @Test
  void entries_cannotBeChangedOrRemoved() throws Exception {
    saveUser(email, Role.CUSTOMER);
    login(email, password, null).andExpect(status().isOk());

    assertThatThrownBy(() ->
            jdbc.sql("update audit_events set action = 'NOTHING' where tenant_id = ?")
                .param(tenantId)
                .update())
        .hasMessageContaining("permission denied for table audit_events");
    assertThatThrownBy(
            () -> jdbc.sql("delete from audit_events where tenant_id = ?").param(tenantId).update())
        .hasMessageContaining("permission denied for table audit_events");
    assertThatThrownBy(() -> jdbc.sql("truncate audit_events").update())
        .hasMessageContaining("permission denied for table audit_events");
    assertThat(actions()).containsExactly("SIGN_IN_SUCCEEDED");
  }

  /** Creates a tenant and makes it the one the following requests and rows belong to. */
  private void useNewTenant() {
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  private ResultActions login(String email, String password, String requestId) throws Exception {
    var request =
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .header("User-Agent", BROWSER)
            .with(servletRequest -> {
              servletRequest.setRemoteAddr(clientIp);
              return servletRequest;
            })
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password)));
    if (requestId != null) {
      request.header("X-Request-Id", requestId);
    }
    return mvc.perform(request);
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/refresh").header("X-Tenant", slug).cookie(cookie).with(csrf()));
  }

  private List<String> actions() {
    return rows().stream().map(row -> row.get("action")).toList();
  }

  /** The tenant's entries in insert order, with nulls as empty strings. */
  private List<Map<String, String>> rows() {
    return jdbc.sql(
            """
            select action, outcome, coalesce(actor_id::text, '') as actor,
                   coalesce(target_type || ':' || target_id, '') as target,
                   coalesce(client_ip, '') as ip, coalesce(user_agent, '') as agent,
                   coalesce(request_id, '') as request
              from audit_events where tenant_id = ? order by created_at, id
            """)
        .param(tenantId)
        .query((rs, row) ->
            Map.of(
                "action", rs.getString("action"),
                "outcome", rs.getString("outcome"),
                "actor", rs.getString("actor"),
                "target", rs.getString("target"),
                "ip", rs.getString("ip"),
                "agent", rs.getString("agent"),
                "request", rs.getString("request")))
        .list();
  }

  private User saveUser(String email, Role role) {
    return inTransaction(
        () -> users.save(new User(email, passwordEncoder.encode(password), "Ana", role)));
  }

  /** Runs repository work for the test's tenant, which the repositories require to be bound. */
  @SuppressWarnings("try")
  private <T> T inTransaction(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transactions.execute(status -> work.get());
    }
  }

  private String accessToken(MvcResult result) throws Exception {
    return (String)
        json.readValue(result.getResponse().getContentAsString(), Map.class).get("accessToken");
  }

  private static Cookie refreshCookie(MvcResult result) {
    return result.getResponse().getCookie(SignInController.REFRESH_COOKIE);
  }

  private static String sha256(String value) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
  }
}

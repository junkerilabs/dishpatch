package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sign-up and sign-in through the whole filter chain (security, tenant resolution) against
 * Postgres. Rows are committed, as in production, so each test uses its own tenant.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class SignInIT {

  private static final String PASSWORD = "correct horse battery";

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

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
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  @Test
  void register_thenLogin_returnsCustomerTokenAndRefreshCookie() throws Exception {
    register("Ana@Example.com", PASSWORD).andExpect(status().isAccepted());

    MvcResult result = login("ana@example.com", PASSWORD).andExpect(status().isOk()).andReturn();

    assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    Map<?, ?> body = json.readValue(result.getResponse().getContentAsString(), Map.class);
    assertThat(body.get("tokenType")).isEqualTo("Bearer");
    Map<?, ?> claims = claims((String) body.get("accessToken"));
    assertThat(claims.get("aud")).isEqualTo("customer");
    assertThat(claims.get("roles")).isEqualTo(List.of("CUSTOMER"));
    assertThat(claims.get("tenant")).isEqualTo(tenantId.toString());

    String setCookie = result.getResponse().getHeader("Set-Cookie");
    assertThat(setCookie)
        .startsWith(SignInController.REFRESH_COOKIE + "=")
        .contains("Path=/api/v1/auth")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .contains("Max-Age=");
    Cookie cookie = result.getResponse().getCookie(SignInController.REFRESH_COOKIE);
    assertThat(
            jdbc.sql("select count(*) from refresh_tokens where token_hash = ? and tenant_id = ?")
                .params(sha256(cookie.getValue()), tenantId)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void register_takenEmail_answersTheSameAndKeepsTheFirstAccount() throws Exception {
    register("ana@example.com", PASSWORD).andExpect(status().isAccepted());
    register("ANA@example.com", "another long password").andExpect(status().isAccepted());

    login("ana@example.com", PASSWORD).andExpect(status().isOk());
    login("ana@example.com", "another long password").andExpect(status().isUnauthorized());
  }

  @Test
  void register_shortPassword_isRefusedByThePolicy() throws Exception {
    register("ana@example.com", "short")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PASSWORD_TOO_SHORT"));
  }

  @Test
  void login_wrongPasswordAndUnknownEmail_getTheSameRefusal() throws Exception {
    saveUser("ana@example.com", Role.CUSTOMER);

    String wrongPassword =
        login("ana@example.com", "not the password")
            .andExpect(status().isUnauthorized())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String unknownEmail =
        login("nobody@example.com", "not the password")
            .andExpect(status().isUnauthorized())
            .andReturn()
            .getResponse()
            .getContentAsString();

    Map<?, ?> first = json.readValue(wrongPassword, Map.class);
    Map<?, ?> second = json.readValue(unknownEmail, Map.class);
    assertThat(first.get("code")).isEqualTo("INVALID_CREDENTIALS");
    for (String field : new String[] {"code", "title", "detail", "status", "type"}) {
      assertThat(second.get(field)).as(field).isEqualTo(first.get(field));
    }
  }

  @Test
  void login_fiveWrongPasswords_locksTheAccountUntilTheLockRunsOut() throws Exception {
    User user = saveUser("ana@example.com", Role.CUSTOMER);
    for (int i = 0; i < 5; i++) {
      login("ana@example.com", "not the password").andExpect(status().isUnauthorized());
    }
    assertThat(failedCount(user)).isEqualTo(5);
    Instant lockedUntil = lockedUntil(user);
    assertThat(lockedUntil).isAfter(Instant.now().plusSeconds(50));

    // Locked: the right password gets the same refusal as a wrong one.
    login("ana@example.com", PASSWORD)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

    // A further wrong password doubles the lock.
    login("ana@example.com", "not the password").andExpect(status().isUnauthorized());
    assertThat(lockedUntil(user)).isAfter(Instant.now().plusSeconds(110));

    // Once the lock runs out, the right password signs in and clears the count.
    jdbc.sql("update users set locked_until = now() - interval '1 second' where id = ?")
        .param(user.getId())
        .update();
    login("ana@example.com", PASSWORD).andExpect(status().isOk());
    assertThat(failedCount(user)).isZero();
    assertThat(lockedUntil(user)).isNull();
  }

  @Test
  @SuppressWarnings("try")
  void login_wrongPasswords_leaveTheSameEmailInAnotherTenantAlone() throws Exception {
    final User user = saveUser("ana@example.com", Role.CUSTOMER);
    UUID otherTenant = UUID.randomUUID();
    String otherSlug = "t-" + otherTenant;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(otherTenant, otherSlug, otherSlug)
        .update();
    User other;
    try (TenantContext.Scope scope = TenantContext.open(otherTenant)) {
      other =
          users.save(
              new User("ana@example.com", passwordEncoder.encode(PASSWORD), "Ana", Role.CUSTOMER));
    }

    for (int i = 0; i < 5; i++) {
      login("ana@example.com", "not the password").andExpect(status().isUnauthorized());
    }

    assertThat(failedCount(user)).isEqualTo(5);
    assertThat(failedCount(other)).isZero();
    assertThat(lockedUntil(other)).isNull();
  }

  @Test
  void login_staffUser_getsStaffToken() throws Exception {
    saveUser("chef@example.com", Role.MANAGER);

    MvcResult result = login("chef@example.com", PASSWORD).andExpect(status().isOk()).andReturn();

    Map<?, ?> body = json.readValue(result.getResponse().getContentAsString(), Map.class);
    Map<?, ?> claims = claims((String) body.get("accessToken"));
    assertThat(claims.get("aud")).isEqualTo("staff");
    assertThat(claims.get("roles")).isEqualTo(List.of("MANAGER"));
  }

  @Test
  void login_disabledUser_isRefused() throws Exception {
    User user = saveUser("ana@example.com", Role.CUSTOMER);
    user.disable();
    asTenant(() -> users.save(user));

    login("ana@example.com", PASSWORD)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
  }

  @Test
  void login_accountOfAnotherTenant_isRefused() throws Exception {
    saveUser("ana@example.com", Role.CUSTOMER);
    String otherSlug = "t-" + UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), otherSlug, otherSlug)
        .update();

    mvc.perform(
            post("/api/v1/auth/login")
                .with(csrf())
                .header("X-Tenant", otherSlug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentials("ana@example.com", PASSWORD)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void login_withoutCsrfToken_isForbidden() throws Exception {
    saveUser("ana@example.com", Role.CUSTOMER);

    mvc.perform(
            post("/api/v1/auth/login")
                .header("X-Tenant", slug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentials("ana@example.com", PASSWORD)))
        .andExpect(status().isForbidden());
  }

  @Test
  void login_overlongPassword_isRefusedNotAnError() throws Exception {
    saveUser("ana@example.com", Role.CUSTOMER);

    login("ana@example.com", "x".repeat(200)).andExpect(status().isUnauthorized());
  }

  @Test
  void login_weakerStoredHash_isUpgradedAfterSignIn() throws Exception {
    User user =
        asTenant(() ->
            users.save(
                new User(
                    "ana@example.com",
                    "{bcrypt}" + new BCryptPasswordEncoder(4).encode(PASSWORD),
                    "Ana",
                    Role.CUSTOMER)));

    login("ana@example.com", PASSWORD).andExpect(status().isOk());

    String stored = asTenant(() -> users.findById(user.getId()).orElseThrow().getPasswordHash());
    assertThat(stored).startsWith("{bcrypt}$2a$12$");
    assertThat(passwordEncoder.matches(PASSWORD, stored)).isTrue();
  }

  private ResultActions register(String email, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/register")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(
                    Map.of("email", email, "password", password, "name", "Ana"))));
  }

  private ResultActions login(String email, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(credentials(email, password)));
  }

  private String credentials(String email, String password) {
    return json.writeValueAsString(Map.of("email", email, "password", password));
  }

  private User saveUser(String email, Role role) {
    return asTenant(
        () -> users.save(new User(email, passwordEncoder.encode(PASSWORD), "Ana", role)));
  }

  /** Runs repository work for the test's tenant, which the repositories require to be bound. */
  @SuppressWarnings("try")
  private <T> T asTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }

  private int failedCount(User user) {
    return jdbc.sql("select failed_login_count from users where id = ?")
        .param(user.getId())
        .query(Integer.class)
        .single();
  }

  private Instant lockedUntil(User user) {
    return jdbc.sql("select locked_until from users where id = ?")
        .param(user.getId())
        .query((rs, row) -> Optional.ofNullable(rs.getTimestamp(1)))
        .single()
        .map(Timestamp::toInstant)
        .orElse(null);
  }

  private Map<?, ?> claims(String token) {
    String payload = token.split("\\.")[1];
    return json.readValue(Base64.getUrlDecoder().decode(payload), Map.class);
  }

  private static String sha256(String value) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
  }
}

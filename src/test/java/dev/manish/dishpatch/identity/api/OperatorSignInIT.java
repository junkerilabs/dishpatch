package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.http.Cookie;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Platform operators sign in, refresh and sign out through the whole filter chain (KAN-155). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class OperatorSignInIT {

  private static final String OPERATOR_PASSWORD = TestData.password();
  private static final String AUTH = OperatorSignInController.AUTH_PATH;

  @Autowired private MockMvc mvc;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private Operator operator;

  @BeforeEach
  void createOperator() {
    jdbc = JdbcClient.create(dataSource);
    operator =
        operators.saveAndFlush(
            new Operator(TestData.email(), passwordEncoder.encode(OPERATOR_PASSWORD), "Olga"));
  }

  @AfterEach
  void removeOperator() {
    jdbc.sql("delete from platform_operators where id = ?").param(operator.getId()).update();
  }

  @Test
  void login_givesAnOperatorTokenForPlatformRoutesOnly() throws Exception {
    MvcResult result =
        login(operator.getEmail().toUpperCase(), OPERATOR_PASSWORD)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andReturn();

    String accessToken = accessToken(result);
    Map<?, ?> claims = claims(accessToken);
    assertThat(claims.get("aud")).isEqualTo("operator");
    assertThat(claims.get("sub")).isEqualTo(operator.getId().toString());
    assertThat(claims.get("roles")).isEqualTo(List.of("OPERATOR"));
    assertThat(claims.containsKey("tenant")).isFalse();
    assertThat(((Number) claims.get("exp")).longValue() - ((Number) claims.get("iat")).longValue())
        .isEqualTo(300);
    assertThat(result.getResponse().getHeader("Set-Cookie"))
        .startsWith("%s=".formatted(OperatorSignInController.REFRESH_COOKIE_KEY))
        .contains("Path=%s".formatted(AUTH))
        .contains("HttpOnly")
        .contains("SameSite=Strict");
    mvc.perform(get("/api/v1/platform/plans").header("Authorization", bearer(accessToken)))
        .andExpect(status().isOk());
    mvc.perform(
            get("/api/v1/admin/locations")
                .header("X-Tenant", "any")
                .header("Authorization", bearer(accessToken)))
        .andExpect(status().isUnauthorized());
    assertThat(actions()).contains("OPERATOR_SIGN_IN_SUCCEEDED");
    assertThat(operators.findById(operator.getId()).orElseThrow().getLastSignInAt()).isPresent();
  }

  @Test
  void tenantToken_isRefusedOnPlatformRoutes() throws Exception {
    String staff =
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), UUID.randomUUID(), List.of("OWNER"))
            .value();

    mvc.perform(get("/api/v1/platform/plans").header("Authorization", bearer(staff)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void wrongPasswords_lockTheAccountAfterThree() throws Exception {
    for (int attempt = 0; attempt < 3; attempt++) {
      login(operator.getEmail(), TestData.password())
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    login(TestData.email(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    assertThat(actions())
        .contains("OPERATOR_SIGN_IN_FAILED", "OPERATOR_LOCKED", "OPERATOR_SIGN_IN_WHILE_LOCKED");
    assertThat(operators.findById(operator.getId()).orElseThrow().getLockedUntil()).isPresent();
  }

  @Test
  void wrongPasswordWhileLocked_isNotCountedAndKeepsTheLock() throws Exception {
    for (int attempt = 0; attempt < 3; attempt++) {
      login(operator.getEmail(), TestData.password()).andExpect(status().isUnauthorized());
    }
    Operator locked = operators.findById(operator.getId()).orElseThrow();

    login(operator.getEmail(), TestData.password())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

    Operator after = operators.findById(operator.getId()).orElseThrow();
    assertThat(after.getLockedUntil()).isEqualTo(locked.getLockedUntil());
    assertThat(after.getFailedLoginCount()).isEqualTo(locked.getFailedLoginCount());
    assertThat(actions()).contains("OPERATOR_SIGN_IN_WHILE_LOCKED");
  }

  @Test
  void disabledOperator_cannotSignInOrRefresh() throws Exception {
    Cookie cookie = refreshCookie(login(operator.getEmail(), OPERATOR_PASSWORD));
    transactions.executeWithoutResult(
        status -> operators.findById(operator.getId()).orElseThrow().disable());

    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    refresh(cookie)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    assertThat(actions()).contains("OPERATOR_SIGN_IN_WHILE_DISABLED");
  }

  @Test
  void refresh_rotatesAndLogoutEndsTheSession() throws Exception {
    Cookie first = refreshCookie(login(operator.getEmail(), OPERATOR_PASSWORD));

    ResultActions refreshed = refresh(first).andExpect(status().isOk());
    Cookie second = refreshCookie(refreshed);
    assertThat(second.getValue()).isNotEqualTo(first.getValue());
    assertThat(claims(accessToken(refreshed.andReturn())).get("aud")).isEqualTo("operator");

    mvc.perform(post("%s/logout".formatted(AUTH)).cookie(second).with(csrf()))
        .andExpect(status().isNoContent());
    refresh(second).andExpect(status().isUnauthorized());
    mvc.perform(post("%s/logout".formatted(AUTH)).with(csrf())).andExpect(status().isNoContent());
    mvc.perform(post("%s/refresh".formatted(AUTH)).with(csrf()))
        .andExpect(status().isUnauthorized());
    Cookie blank = new Cookie(OperatorSignInController.REFRESH_COOKIE_KEY, " ");
    refresh(blank).andExpect(status().isUnauthorized());
    mvc.perform(post("%s/logout".formatted(AUTH)).cookie(blank).with(csrf()))
        .andExpect(status().isNoContent());
    mvc.perform(get("%s/csrf".formatted(AUTH))).andExpect(status().isNoContent());
  }

  @Test
  void login_withHashWithoutScheme_upgradesTheStoredHash() throws Exception {
    jdbc.sql("update platform_operators set password_hash = ? where id = ?")
        .params(passwordEncoder.encode(OPERATOR_PASSWORD).replace("{bcrypt}", ""), operator.getId())
        .update();

    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isOk());

    assertThat(operators.findById(operator.getId()).orElseThrow().getPasswordHash())
        .startsWith("{bcrypt}");
  }

  @Test
  void refresh_whileLocked_endsTheSession() throws Exception {
    Cookie cookie = refreshCookie(login(operator.getEmail(), OPERATOR_PASSWORD));
    jdbc.sql("update platform_operators set locked_until = ? where id = ?")
        .param(OffsetDateTime.now(ZoneOffset.UTC).plusHours(1))
        .param(operator.getId())
        .update();

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  private ResultActions login(String email, String password) throws Exception {
    return mvc.perform(
        post("%s/login".formatted(AUTH))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password))));
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(post("%s/refresh".formatted(AUTH)).cookie(cookie).with(csrf()));
  }

  private static Cookie refreshCookie(ResultActions response) {
    return response
        .andReturn()
        .getResponse()
        .getCookie(OperatorSignInController.REFRESH_COOKIE_KEY);
  }

  private String accessToken(MvcResult result) throws Exception {
    return (String)
        json.readValue(result.getResponse().getContentAsString(), Map.class).get("accessToken");
  }

  private static String bearer(String token) {
    return "Bearer %s".formatted(token);
  }

  private Map<?, ?> claims(String token) {
    return json.readValue(Base64.getUrlDecoder().decode(token.split("\\.")[1]), Map.class);
  }

  private List<String> actions() {
    return jdbc.sql(
            """
            select action from platform_audit_events where target_id in (?, ?)
            order by created_at
            """)
        .params(operator.getId().toString(), operator.getEmail())
        .query(String.class)
        .list();
  }
}

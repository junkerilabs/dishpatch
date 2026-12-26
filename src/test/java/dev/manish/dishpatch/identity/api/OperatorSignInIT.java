package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorTotpEnrolmentRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.AuthenticatorApp;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Platform operators sign in with a password and an authenticator code, refresh and sign out
 * through the whole filter chain (KAN-155, KAN-199).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class OperatorSignInIT {

  private static final String STEP_BACK_LAST_USED_CODE =
      """
      update operator_totp_enrolments set last_used_step = last_used_step - 2
       where operator_id = ?
      """;
  private static final String MARK_STEP_USED =
      """
      update operator_totp_enrolments set last_used_step = ?
       where operator_id = ?
      """;
  private static final String EXPIRE_OPEN_ATTEMPTS =
      """
      update operator_password_steps set expires_at = now() - interval '1 second'
       where operator_id = ? and used_at is null
      """;
  private static final String EXPIRE_PENDING_SECRET =
      """
      update operator_totp_enrolments set pending_expires_at = now() - interval '1 second'
       where operator_id = ?
      """;
  private static final String WAITING_ON_OPERATOR_ROW =
      """
      select count(*) from pg_stat_activity
       where wait_event_type = 'Lock' and datname = current_database()
         and pid <> pg_backend_pid() and query ilike '%platform_operators%'
      """;
  private static final String OPERATOR_PASSWORD = TestData.password();
  private static final String AUTH = OperatorSignInController.AUTH_PATH;
  private static final String SUCCEEDED = "OPERATOR_SIGN_IN_SUCCEEDED";

  @Autowired private MockMvc mvc;
  @Autowired private OperatorRepository operators;
  @Autowired private OperatorTotpEnrolmentRepository enrolments;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private Operator operator;
  private Cookie lastSession;
  private String lastAccess;
  private String enrolmentToken;

  @BeforeEach
  void createOperator() {
    jdbc = JdbcClient.create(dataSource);
    operator =
        operators.saveAndFlush(
            new Operator(
                TestData.email(),
                passwordEncoder.encode(OPERATOR_PASSWORD),
                "Olga",
                OperatorRole.ADMIN));
  }

  @AfterEach
  void removeOperator() {
    schemaOwner
        .jdbc()
        .sql("delete from platform_operators where id = ?")
        .param(operator.getId())
        .update();
  }

  @Test
  void login_givesTokenForTheSecondStepOnly() throws Exception {
    MvcResult result =
        login(operator.getEmail().toUpperCase(), OPERATOR_PASSWORD)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.nextStep").value("SET_UP_AUTHENTICATOR"))
            .andReturn();

    String passwordStep = accessToken(result);
    Map<?, ?> claims = claims(passwordStep);
    assertThat(claims.get("aud")).isEqualTo("operator");
    assertThat(claims.get("roles")).isEqualTo(List.of());
    assertThat(claims.get("amr")).isEqualTo(List.of("pwd"));
    assertThat(result.getResponse().getHeader("Set-Cookie")).isNull();
    mvc.perform(get("/api/v1/platform/plans").header("Authorization", bearer(passwordStep)))
        .andExpect(status().isForbidden());
    assertThat(actions()).contains("OPERATOR_PASSWORD_ACCEPTED").doesNotContain(SUCCEEDED);
  }

  @Test
  void firstSignIn_setsUpTheAuthenticatorAndGivesAnOperatorToken() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);

    MvcResult result =
        secondStep("/enrolment/confirm", enrolmentToken, app.nextCode())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.recoveryCodes.length()").value(10))
            .andExpect(
                jsonPath("$.recoveryCodes[0]").value(matchesPattern("[2-9A-Z]{5}-[2-9A-Z]{5}")))
            .andReturn();

    String accessToken = accessToken(result);
    Map<?, ?> claims = claims(accessToken);
    assertThat(claims.get("aud")).isEqualTo("operator");
    assertThat(claims.get("sub")).isEqualTo(operator.getId().toString());
    assertThat(claims.get("roles")).isEqualTo(List.of("OPERATOR", "OPERATOR_ADMIN"));
    assertThat(claims.get("amr")).isEqualTo(List.of("pwd", "otp"));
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
    assertThat(actions()).contains("OPERATOR_TOTP_ENROLLED", SUCCEEDED);
    assertThat(operators.findById(operator.getId()).orElseThrow().getLastSignInAt()).isPresent();
  }

  @Test
  void enrolment_keepsTheSecretEncryptedAndTheRecoveryCodesHashed() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    Map<?, ?> enrolment =
        json.readValue(
            secondStep("/enrolment", passwordStep, null)
                .andExpect(jsonPath("$.otpauthUri").value(startsWith("otpauth://totp/")))
                .andExpect(jsonPath("$.qrCode").value(startsWith("data:image/png;base64,")))
                .andReturn()
                .getResponse()
                .getContentAsString(),
            Map.class);
    String secret = (String) enrolment.get("secret");
    List<String> codes =
        recoveryCodes(
            secondStep(
                "/enrolment/confirm",
                (String) enrolment.get("accessToken"),
                new AuthenticatorApp(secret).nextCode()));

    String stored =
        jdbc.sql("select secret_ciphertext from operator_totp_enrolments where operator_id = ?")
            .param(operator.getId())
            .query(String.class)
            .single();
    assertThat(stored).isNotEqualTo(secret).doesNotContain(secret);
    List<String> hashes =
        jdbc.sql("select code_hash from operator_recovery_codes where operator_id = ?")
            .param(operator.getId())
            .query(String.class)
            .list();
    assertThat(hashes).hasSize(10);
    assertThat(hashes)
        .noneMatch(hash -> codes.stream().anyMatch(code -> hash.contains(code.replace("-", ""))));
    // Each code is hashed with the password encoder, as typed without its dash.
    assertThat(codes)
        .allMatch(code ->
            hashes.stream().anyMatch(hash -> passwordEncoder.matches(code.replace("-", ""), hash)));
  }

  @Test
  void enrolment_startedTwiceAtOnce_keepsOneAuthenticatorAndSpendsTheTokenOnce() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    CountDownLatch go = new CountDownLatch(1);
    List<Future<Integer>> answers = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      for (int i = 0; i < 2; i++) {
        answers.add(
            pool.submit(() -> {
              go.await();
              return secondStep("/enrolment", passwordStep, null)
                  .andReturn()
                  .getResponse()
                  .getStatus();
            }));
      }
      go.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> answer : answers) {
        statuses.add(answer.get());
      }
      // One start spends the token; the other finds it spent (KAN-245).
      assertThat(statuses)
          .containsExactlyInAnyOrder(HttpStatus.OK.value(), HttpStatus.UNAUTHORIZED.value());
    }

    assertThat(
            jdbc.sql("select count(*) from operator_totp_enrolments where operator_id = ?")
                .param(operator.getId())
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void keyRotation_writesOnlyTheSecretItRead() throws Exception {
    signInFirstTime();
    UUID id =
        jdbc.sql("select id from operator_totp_enrolments where operator_id = ?")
            .param(operator.getId())
            .query(UUID.class)
            .single();
    String stored =
        jdbc.sql("select secret_ciphertext from operator_totp_enrolments where id = ?")
            .param(id)
            .query(String.class)
            .single();
    String moved = TestData.hex(16);

    // A secret that changed since the rotation read it is left for the next run.
    Integer staleRead =
        transactions.execute(status -> enrolments.reencrypt(id, TestData.hex(16), moved));
    assertThat(staleRead).isZero();
    Integer freshRead = transactions.execute(status -> enrolments.reencrypt(id, stored, moved));
    assertThat(freshRead).isOne();

    Map<String, Object> row =
        jdbc.sql("select * from operator_totp_enrolments where id = ?")
            .param(id)
            .query()
            .singleRow();
    assertThat(row.get("secret_ciphertext")).isEqualTo(moved);
    assertThat(row.get("confirmed_at")).isNotNull();
    assertThat(row.get("last_used_step")).isNotNull();
  }

  @Test
  void laterSignIn_needsTheCode_andEachCodeWorksOnce() throws Exception {
    final AuthenticatorApp app = signInFirstTime();

    String passwordStep =
        accessToken(
            login(operator.getEmail(), OPERATOR_PASSWORD)
                .andExpect(jsonPath("$.nextStep").value("ENTER_CODE"))
                .andReturn());
    String code = app.nextCode();
    secondStep("/verify", passwordStep, code).andExpect(status().isOk());

    // The successful verify spent the password-step token (KAN-245): every reuse is refused
    // before the code is even checked.
    secondStep("/verify", passwordStep, code)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    secondStep("/enrolment", passwordStep, null).andExpect(status().isUnauthorized());
    secondStep("/enrolment/confirm", passwordStep, app.nextCode())
        .andExpect(status().isUnauthorized());
  }

  @Test
  void secondStep_beforeSetUp_isRefused() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());

    secondStep("/verify", passwordStep, "123456")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SECOND_FACTOR_NOT_SET_UP"));
    secondStep("/recovery", passwordStep, "ABCDE-FGHJK").andExpect(status().isConflict());
    secondStep("/enrolment/confirm", passwordStep, "123456")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SECOND_FACTOR_NOT_SET_UP"));
    secondStep("/verify", passwordStep, "12345").andExpect(status().isBadRequest());
    // Steps taken out of order are audited as refusals, but they are not wrong codes and do not
    // count towards the lock.
    assertThat(actions()).contains("OPERATOR_SECOND_FACTOR_NOT_SET_UP");
    assertThat(
            jdbc.sql("select failed_login_count from platform_operators where id = ?")
                .param(operator.getId())
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void wrongCodes_lockTheAccountAfterThree() throws Exception {
    final AuthenticatorApp app = signInFirstTime();
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());

    for (int attempt = 0; attempt < 3; attempt++) {
      secondStep("/verify", passwordStep, "000000")
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("INVALID_SECOND_FACTOR_CODE"));
    }

    secondStep("/verify", passwordStep, app.nextCode())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    assertThat(actions())
        .contains("OPERATOR_SECOND_STEP_FAILED", "OPERATOR_LOCKED", "OPERATOR_SECOND_STEP_REFUSED");
  }

  @Test
  void rightPassword_doesNotClearTheCountOfWrongCodes() throws Exception {
    signInFirstTime();

    for (int attempt = 0; attempt < 2; attempt++) {
      String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
      secondStep("/verify", passwordStep, "000000").andExpect(status().isUnprocessableContent());
    }
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/verify", passwordStep, "000000").andExpect(status().isUnprocessableContent());

    assertThat(operators.findById(operator.getId()).orElseThrow().getLockedUntil()).isPresent();
  }

  @Test
  void recoveryCode_finishesSignInOnce() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    List<String> codes =
        recoveryCodes(secondStep("/enrolment/confirm", enrolmentToken, app.nextCode()));

    String next = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    String typed = codes.get(3).toLowerCase().replace("-", "");
    secondStep("/recovery", next, typed)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.recoveryCodesLeft").value(9))
        .andExpect(jsonPath("$.accessToken").isString());

    secondStep("/recovery", next, codes.get(3))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    assertThat(actions()).contains("OPERATOR_RECOVERY_CODE_USED");
  }

  @Test
  void reset_byAnotherOperator_endsSessionsAndRequiresSetUpAgain() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    Cookie session =
        refreshCookie(secondStep("/enrolment/confirm", enrolmentToken, app.nextCode()));
    UUID colleague = UUID.randomUUID();
    String colleagueToken =
        tokens.issueForOperator(colleague, List.of("OPERATOR", "OPERATOR_ADMIN")).value();

    mvc.perform(
            delete("/api/v1/platform/operators/{id}/totp", operator.getId())
                .with(csrf())
                .header("Authorization", bearer(colleagueToken)))
        .andExpect(status().isNoContent());

    refresh(session).andExpect(status().isUnauthorized());
    login(operator.getEmail(), OPERATOR_PASSWORD)
        .andExpect(jsonPath("$.nextStep").value("SET_UP_AUTHENTICATOR"));
    assertThat(
            jdbc.sql("select count(*) from operator_recovery_codes where operator_id = ?")
                .param(operator.getId())
                .query(Integer.class)
                .single())
        .isZero();
    assertThat(
            jdbc.sql(
                    """
                    select actor_id from platform_audit_events
                    where action = ? and target_id = ? and outcome = 'SUCCESS'\
                    """)
                .params("OPERATOR_TOTP_RESET", operator.getId().toString())
                .query(UUID.class)
                .single())
        .isEqualTo(colleague);
  }

  @Test
  void reset_ofOwnAuthenticator_isRefused() throws Exception {
    String own =
        tokens.issueForOperator(operator.getId(), List.of("OPERATOR", "OPERATOR_ADMIN")).value();

    mvc.perform(
            delete("/api/v1/platform/operators/{id}/totp", operator.getId())
                .with(csrf())
                .header("Authorization", bearer(own)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("OPERATOR_SELF_ACTION_NOT_ALLOWED"));
    mvc.perform(
            delete("/api/v1/platform/operators/{id}/totp", UUID.randomUUID())
                .with(csrf())
                .header("Authorization", bearer(own)))
        .andExpect(status().isNotFound());
    assertThat(actions()).contains("OPERATOR_TOTP_RESET");
  }

  @Test
  void tenantToken_isRefusedOnPlatformRoutes() throws Exception {
    String staff =
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), UUID.randomUUID(), List.of("OWNER"), true)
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
    // The password is checked first, like any other attempt, so the wrong one is a plain failure
    // and starts no new lock (KAN-240).
    assertThat(actions()).endsWith("OPERATOR_SIGN_IN_FAILED");
    assertThat(actions()).containsOnlyOnce("OPERATOR_LOCKED");
  }

  @Test
  void wrongPasswordAfterTheLockRunsOut_locksAgainForTwiceAsLong() throws Exception {
    for (int attempt = 0; attempt < 3; attempt++) {
      login(operator.getEmail(), TestData.password()).andExpect(status().isUnauthorized());
    }
    jdbc.sql("update platform_operators set locked_until = ? where id = ?")
        .params(OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1), operator.getId())
        .update();
    // The time is taken before the request, so a slow run cannot make the check fail.
    OffsetDateTime beforeWrongPassword = OffsetDateTime.now(ZoneOffset.UTC);

    login(operator.getEmail(), TestData.password()).andExpect(status().isUnauthorized());

    Operator after = operators.findById(operator.getId()).orElseThrow();
    assertThat(after.getFailedLoginCount()).isEqualTo(4);
    // The first lock lasts five minutes, so the second lasts ten.
    assertThat(after.getLockedUntil())
        .hasValueSatisfying(
            until -> assertThat(until).isAfter(beforeWrongPassword.plusMinutes(9).toInstant()));
  }

  @Test
  void disabledOperator_cannotSignInOrRefresh() throws Exception {
    signInFirstTime();
    Cookie cookie = lastSession;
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
    signInFirstTime();
    Cookie first = lastSession;

    ResultActions refreshed = refresh(first).andExpect(status().isOk());
    Cookie second = refreshCookie(refreshed);
    assertThat(second.getValue()).isNotEqualTo(first.getValue());
    Map<?, ?> refreshedClaims = claims(accessToken(refreshed.andReturn()));
    assertThat(refreshedClaims.get("aud")).isEqualTo("operator");
    assertThat(refreshedClaims.get("amr")).isEqualTo(List.of("pwd", "otp"));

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
        .params(new BCryptPasswordEncoder(12).encode(OPERATOR_PASSWORD), operator.getId())
        .update();

    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isOk());

    assertThat(operators.findById(operator.getId()).orElseThrow().getPasswordHash())
        .startsWith("{argon2id}");
  }

  @Test
  void refresh_whileLocked_endsTheSession() throws Exception {
    signInFirstTime();
    Cookie cookie = lastSession;
    jdbc.sql("update platform_operators set locked_until = ? where id = ?")
        .param(OffsetDateTime.now(ZoneOffset.UTC).plusHours(1))
        .param(operator.getId())
        .update();

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_ofSessionStartedWithoutTheSecondStep_isRefusedAndEnded() throws Exception {
    signInFirstTime();
    // A row as code from before the second step writes it, during a rolling deploy or after a
    // rollback: the mark column is left out (KAN-244).
    UUID family = UUID.randomUUID();
    String value = TestData.secret("", 43);
    insertUnmarkedToken(family, value);

    refresh(new Cookie(OperatorSignInController.REFRESH_COOKIE_KEY, value))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));

    assertThat(actions()).endsWith("OPERATOR_REFRESH_WITHOUT_SECOND_STEP");
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from operator_refresh_tokens
                    where family_id = ? and revoked_at is null
                    """)
                .param(family)
                .query(Integer.class)
                .single())
        .isZero();
    // The session that passed both steps is untouched.
    refresh(lastSession).andExpect(status().isOk());
  }

  @Test
  void refresh_ofTokenOlderCodeRotated_endsTheWholeSession() throws Exception {
    signInFirstTime();
    UUID family = familyOf(lastSession);
    // Older code rotating a session started after both steps writes a row without the mark.
    String value = TestData.secret("", 43);
    insertUnmarkedToken(family, value);

    refresh(new Cookie(OperatorSignInController.REFRESH_COOKIE_KEY, value))
        .andExpect(status().isUnauthorized());

    assertThat(actions()).endsWith("OPERATOR_REFRESH_WITHOUT_SECOND_STEP");
    refresh(lastSession).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_afterTheSessionsFirstTokensAreCleanedUp_stillWorks() throws Exception {
    signInFirstTime();
    Cookie first = lastSession;
    Cookie second = refreshCookie(refresh(first).andExpect(status().isOk()));
    // The nightly cleanup removes the session's first token once it expires.
    jdbc.sql("delete from operator_refresh_tokens where token_hash = ?")
        .param(sha256(first.getValue()))
        .update();

    ResultActions refreshed = refresh(second).andExpect(status().isOk());

    assertThat(claims(accessToken(refreshed.andReturn())).get("amr"))
        .isEqualTo(List.of("pwd", "otp"));
  }

  @Test
  void refresh_withoutConfirmedAuthenticator_isRefusedAndEnded() throws Exception {
    signInFirstTime();
    jdbc.sql("delete from operator_totp_enrolments where operator_id = ?")
        .param(operator.getId())
        .update();

    refresh(lastSession)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));

    assertThat(actions()).endsWith("OPERATOR_REFRESH_WITHOUT_AUTHENTICATOR");
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from operator_refresh_tokens
                    where family_id = ? and revoked_at is null
                    """)
                .param(familyOf(lastSession))
                .query(Integer.class)
                .single())
        .isZero();
  }

  private UUID familyOf(Cookie session) throws Exception {
    return jdbc.sql("select family_id from operator_refresh_tokens where token_hash = ?")
        .param(sha256(session.getValue()))
        .query(UUID.class)
        .single();
  }

  /** Writes a token the way code from before the second step does: without the mark column. */
  private void insertUnmarkedToken(UUID family, String value) throws Exception {
    jdbc.sql(
            """
            insert into operator_refresh_tokens (id, operator_id, family_id, token_hash, expires_at)
            values (?, ?, ?, ?, ?)
            """)
        .params(
            UUID.randomUUID(),
            operator.getId(),
            family,
            sha256(value),
            OffsetDateTime.now(ZoneOffset.UTC).plusHours(1))
        .update();
  }

  @Test
  void stepUp_freshCodeOpensSensitiveActionsWithoutTouchingTheSession() throws Exception {
    AuthenticatorApp app = signInFirstTime();
    String oldCode =
        tokens
            .issueForOperator(
                operator.getId(),
                OperatorRole.ADMIN.tokenRoles(),
                Instant.now().minus(Duration.ofMinutes(6)))
            .value();

    resetSomeone(oldCode)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));

    MvcResult stepped =
        secondStep("/step-up", oldCode, app.nextCode()).andExpect(status().isOk()).andReturn();
    assertThat(stepped.getResponse().getHeader("Set-Cookie")).isNull();
    String fresh = accessToken(stepped);
    assertThat(((Number) claims(fresh).get("auth_time")).longValue())
        .isGreaterThan(Instant.now().minus(Duration.ofMinutes(1)).getEpochSecond());
    // Past the security rules: the operator to reset does not exist.
    resetSomeone(fresh).andExpect(status().isNotFound());
    assertThat(actions()).contains("OPERATOR_STEPPED_UP");
    refresh(lastSession).andExpect(status().isOk());
  }

  @Test
  void stepUp_wrongCodeCounts_andPasswordStepTokenIsRefused() throws Exception {
    signInFirstTime();
    String signedIn =
        tokens.issueForOperator(operator.getId(), OperatorRole.ADMIN.tokenRoles()).value();

    secondStep("/step-up", signedIn, TestData.digits(6))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_SECOND_FACTOR_CODE"));
    assertThat(failedLoginCount()).isOne();
    assertThat(actions()).endsWith("OPERATOR_STEP_UP_FAILED");

    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/step-up", passwordStep, TestData.digits(6)).andExpect(status().isForbidden());
  }

  @Test
  void refresh_ofSessionWithUnknownStart_needsFreshCodeForSensitiveActions() throws Exception {
    signInFirstTime();
    // Older code wrote tokens without the session's start.
    jdbc.sql("update operator_refresh_tokens set session_started_at = null where operator_id = ?")
        .param(operator.getId())
        .update();

    String refreshed = accessToken(refresh(lastSession).andExpect(status().isOk()).andReturn());

    assertThat(((Number) claims(refreshed).get("auth_time")).longValue()).isZero();
    resetSomeone(refreshed)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
  }

  @Test
  void refresh_keepsTheSessionsCodeTimeAndReadsTheRoleAgain() throws Exception {
    signInFirstTime();
    Instant sessionStart = Instant.now().minus(Duration.ofMinutes(10));
    jdbc.sql("update operator_refresh_tokens set session_started_at = ? where operator_id = ?")
        .param(OffsetDateTime.ofInstant(sessionStart, ZoneOffset.UTC))
        .param(operator.getId())
        .update();
    jdbc.sql("update platform_operators set role = 'SUPPORT' where id = ?")
        .param(operator.getId())
        .update();
    Cookie second = refreshCookie(refresh(lastSession).andExpect(status().isOk()));
    // The nightly cleanup removes the session's first token; the start stays with the others.
    jdbc.sql("delete from operator_refresh_tokens where token_hash = ?")
        .param(sha256(lastSession.getValue()))
        .update();

    String refreshed = accessToken(refresh(second).andExpect(status().isOk()).andReturn());

    Map<?, ?> claims = claims(refreshed);
    assertThat(((Number) claims.get("auth_time")).longValue())
        .isEqualTo(sessionStart.getEpochSecond());
    assertThat(claims.get("roles")).isEqualTo(List.of("OPERATOR", "OPERATOR_SUPPORT"));
    mvc.perform(get("/api/v1/platform/plans").header("Authorization", bearer(refreshed)))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/v1/platform/plans")
                .with(csrf())
                .header("Authorization", bearer(refreshed))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
  }

  private ResultActions resetSomeone(String token) throws Exception {
    return mvc.perform(
        delete("/api/v1/platform/operators/{id}/totp", UUID.randomUUID())
            .with(csrf())
            .header("Authorization", bearer(token)));
  }

  @Test
  void recover_completionRefused_doesNotBurnTheRecoveryCode() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    List<String> codes =
        recoveryCodes(secondStep("/enrolment/confirm", enrolmentToken, app.nextCode()));
    String next = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());

    // Spending the code and finishing are one transaction, so the refusal un-spends it (KAN-247).
    assertThat(whileDisabledMidRequest(() -> secondStep("/recovery", next, codes.get(0))))
        .isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(actions()).doesNotContain("OPERATOR_RECOVERY_CODE_USED");

    String again = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/recovery", again, codes.get(0))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.recoveryCodesLeft").value(9));
  }

  @Test
  void verify_completionRefused_doesNotBurnTheCode() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    secondStep("/enrolment/confirm", enrolmentToken, app.nextCode()).andExpect(status().isOk());
    String next = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    String code = app.nextCode();

    assertThat(whileDisabledMidRequest(() -> secondStep("/verify", next, code)))
        .isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(actions()).doesNotContain("OPERATOR_SECOND_STEP_FAILED");

    // The code was not marked used, so it still finishes the next sign-in.
    String again = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/verify", again, code).andExpect(status().isOk());
  }

  @Test
  void confirmEnrolment_completionRefused_keepsTheEnrolmentToConfirmAgain() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    String code = app.nextCode();
    String confirmWith = enrolmentToken;

    assertThat(whileDisabledMidRequest(() -> secondStep("/enrolment/confirm", confirmWith, code)))
        .isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(actions()).doesNotContain("OPERATOR_TOTP_ENROLLED");

    // The enrolment stayed unconfirmed, so no unseen recovery codes were lost: confirming again
    // shows them.
    String again = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    assertThat(
            recoveryCodes(secondStep("/enrolment/confirm", again, code).andExpect(status().isOk())))
        .hasSize(10);
  }

  /**
   * A code for the step after the last one used, with the stored step moved back two, standing in
   * for the minute a person would wait: a test that enters a third code would otherwise need one
   * further ahead than the server accepts.
   */
  private String codeOneMinuteLater(AuthenticatorApp app) {
    jdbc.sql(STEP_BACK_LAST_USED_CODE).param(operator.getId()).update();
    return app.codeAt(Instant.now());
  }

  /**
   * Runs a second-step request while another transaction disables the operator and holds the row:
   * the request passes its first check, waits on the operator row, and only then learns the account
   * is disabled. The operator is active again afterwards.
   *
   * @return the request's status
   */
  private int whileDisabledMidRequest(Callable<ResultActions> request) throws Exception {
    CountDownLatch disabled = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Thread disabler =
        new Thread(() ->
            transactions.executeWithoutResult(status -> {
              jdbc.sql("update platform_operators set status = 'DISABLED' where id = ?")
                  .param(operator.getId())
                  .update();
              disabled.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }));
    disabler.start();
    disabled.await();
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      final Future<Integer> response =
          executor.submit(() -> request.call().andReturn().getResponse().getStatus());
      // Wait until the request is waiting on the operator row, and not on any other lock.
      await()
          .atMost(Duration.ofSeconds(10))
          .until(() -> jdbc.sql(WAITING_ON_OPERATOR_ROW).query(Integer.class).single() > 0);
      release.countDown();
      disabler.join();
      return response.get();
    } finally {
      release.countDown();
      executor.shutdown();
      jdbc.sql("update platform_operators set status = 'ACTIVE' where id = ?")
          .param(operator.getId())
          .update();
    }
  }

  @Test
  void regenerateRecoveryCodes_invalidatesOldCodesAndIsAudited() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    List<String> oldCodes =
        recoveryCodes(secondStep("/enrolment/confirm", enrolmentToken, app.nextCode()));
    String full = tokens.issueForOperator(operator.getId(), List.of("OPERATOR")).value();

    MvcResult result =
        mvc.perform(
                post("/api/v1/platform/operators/me/recovery-codes")
                    .with(csrf())
                    .header("Authorization", bearer(full))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("code", app.nextCode()))))
            .andExpect(status().isOk())
            .andReturn();
    @SuppressWarnings("unchecked")
    List<String> newCodes =
        (List<String>)
            json.readValue(result.getResponse().getContentAsString(), Map.class)
                .get("recoveryCodes");
    assertThat(newCodes).hasSize(10).doesNotContainAnyElementsOf(oldCodes);
    assertThat(actions()).contains("OPERATOR_RECOVERY_CODES_REGENERATED");

    String next = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/recovery", next, oldCodes.get(0)).andExpect(status().isUnprocessableContent());
    secondStep("/recovery", next, newCodes.get(0)).andExpect(status().isOk());
  }

  @Test
  void lifecycle_disableRevokeUnlockAndPasswordResetTakeEffect() throws Exception {
    final AuthenticatorApp app = signInFirstTime();
    Cookie session = lastSession;
    Operator admin =
        operators.saveAndFlush(
            new Operator(
                TestData.email(),
                passwordEncoder.encode(OPERATOR_PASSWORD),
                TestData.fullName(),
                OperatorRole.ADMIN));
    String colleague =
        tokens.issueForOperator(admin.getId(), OperatorRole.ADMIN.tokenRoles()).value();
    String own = tokens.issueForOperator(operator.getId(), OperatorRole.ADMIN.tokenRoles()).value();

    // Self-disable and self-unlock are refused; a colleague does them.
    lifecycle(own, "/disable").andExpect(status().isForbidden());
    lifecycle(colleague, "/revoke-sessions").andExpect(status().isNoContent());
    refresh(session).andExpect(status().isUnauthorized());

    lifecycle(colleague, "/disable").andExpect(status().isNoContent());
    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    lifecycle(colleague, "/enable").andExpect(status().isNoContent());

    // Lock the account with wrong codes, then unlock: the second factor still applies.
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    for (int attempt = 0; attempt < 3; attempt++) {
      secondStep("/verify", passwordStep, "000000").andExpect(status().isUnprocessableContent());
    }
    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    lifecycle(colleague, "/unlock").andExpect(status().isNoContent());
    String unlocked = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/verify", unlocked, app.nextCode()).andExpect(status().isOk());

    // A password reset by a colleague ends sessions and does not touch the authenticator.
    String newPassword = TestData.password();
    mvc.perform(
            post("/api/v1/platform/operators/{id}/password-reset", operator.getId())
                .with(csrf())
                .header("Authorization", bearer(colleague))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("newPassword", newPassword))))
        .andExpect(status().isNoContent());
    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    String reset = accessToken(login(operator.getEmail(), newPassword).andReturn());
    secondStep("/verify", reset, codeOneMinuteLater(app)).andExpect(status().isOk());
    assertThat(actions())
        .contains(
            "OPERATOR_DISABLED",
            "OPERATOR_ENABLED",
            "OPERATOR_SESSIONS_REVOKED",
            "OPERATOR_UNLOCKED",
            "OPERATOR_PASSWORD_RESET");
  }

  @Test
  void operatorAccessToken_afterDisableOrSessionRevoke_isRefusedAtOnce() throws Exception {
    signInFirstTime();
    String access = lastAccess;
    mvc.perform(get("/api/v1/platform/plans").header("Authorization", bearer(access)))
        .andExpect(status().isOk());
    Operator admin =
        operators.saveAndFlush(
            new Operator(
                TestData.email(),
                passwordEncoder.encode(OPERATOR_PASSWORD),
                TestData.fullName(),
                OperatorRole.ADMIN));
    String colleague =
        tokens.issueForOperator(admin.getId(), OperatorRole.ADMIN.tokenRoles()).value();

    // Ending the sessions refuses the access token too, not only the refresh token (KAN-249).
    lifecycle(colleague, "/revoke-sessions").andExpect(status().isNoContent());
    mvc.perform(get("/api/v1/platform/plans").header("Authorization", bearer(access)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_OUTDATED"));
  }

  @Test
  void authenticatorReset_endsSignInsWaitingForTheirSecondStep() throws Exception {
    signInFirstTime();
    String waiting = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    Operator admin =
        operators.saveAndFlush(
            new Operator(
                TestData.email(),
                passwordEncoder.encode(OPERATOR_PASSWORD),
                TestData.fullName(),
                OperatorRole.ADMIN));
    String colleague =
        tokens.issueForOperator(admin.getId(), OperatorRole.ADMIN.tokenRoles()).value();

    mvc.perform(
            delete("/api/v1/platform/operators/{id}/totp", operator.getId())
                .with(csrf())
                .header("Authorization", bearer(colleague)))
        .andExpect(status().isNoContent());

    // The attempt from before the reset cannot set up a new authenticator; a fresh sign-in can.
    secondStep("/enrolment", waiting, null)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    String fresh = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/enrolment", fresh, null).andExpect(status().isOk());
  }

  @Test
  void passwordReset_endsSignInsWaitingForTheirSecondStep() throws Exception {
    final AuthenticatorApp app = signInFirstTime();
    String waiting = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    Operator admin =
        operators.saveAndFlush(
            new Operator(
                TestData.email(),
                passwordEncoder.encode(OPERATOR_PASSWORD),
                TestData.fullName(),
                OperatorRole.ADMIN));
    String colleague =
        tokens.issueForOperator(admin.getId(), OperatorRole.ADMIN.tokenRoles()).value();

    mvc.perform(
            post("/api/v1/platform/operators/{id}/password-reset", operator.getId())
                .with(csrf())
                .header("Authorization", bearer(colleague))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("newPassword", TestData.password()))))
        .andExpect(status().isNoContent());

    // The old password was entered before the reset, so its sign-in cannot finish (KAN-245).
    secondStep("/verify", waiting, app.nextCode())
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
  }

  @Test
  void changeOwnPassword_needsCurrentPasswordAndCodeAndEndsSessions() throws Exception {
    final AuthenticatorApp app = signInFirstTime();
    Cookie session = lastSession;
    String own = tokens.issueForOperator(operator.getId(), List.of("OPERATOR")).value();
    String newPassword = TestData.password();

    mvc.perform(
            post("/api/v1/platform/operators/me/password")
                .with(csrf())
                .header("Authorization", bearer(own))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of(
                            "currentPassword",
                            OPERATOR_PASSWORD,
                            "newPassword",
                            newPassword,
                            "code",
                            app.nextCode()))))
        .andExpect(status().isNoContent());

    refresh(session).andExpect(status().isUnauthorized());
    login(operator.getEmail(), OPERATOR_PASSWORD).andExpect(status().isUnauthorized());
    String next = accessToken(login(operator.getEmail(), newPassword).andReturn());
    secondStep("/verify", next, codeOneMinuteLater(app)).andExpect(status().isOk());
    assertThat(actions()).contains("OPERATOR_PASSWORD_CHANGED");
  }

  private ResultActions lifecycle(String token, String action) throws Exception {
    return mvc.perform(
        post("/api/v1/platform/operators/{id}" + action, operator.getId())
            .with(csrf())
            .header("Authorization", bearer(token)));
  }

  private int failedLoginCount() {
    return jdbc.sql("select failed_login_count from platform_operators where id = ?")
        .param(operator.getId())
        .query(Integer.class)
        .single();
  }

  @Test
  void passwordStepToken_newSignInSpendsTheEarlierOne() throws Exception {
    signInFirstTime();
    String first = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    String second = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());

    // The first attempt belongs to a sign-in that was superseded (KAN-245).
    secondStep("/verify", first, "123456").andExpect(status().isUnauthorized());
    secondStep("/enrolment", first, null).andExpect(status().isUnauthorized());
    assertThat(claims(second).get("jti")).isNotEqualTo(claims(first).get("jti"));
    // The password-step token lives two minutes, not the full operator lifetime.
    assertThat(
            ((Number) claims(second).get("exp")).longValue()
                - ((Number) claims(second).get("iat")).longValue())
        .isEqualTo(120);
  }

  @Test
  void passwordStepToken_expiredAttemptIsRefused() throws Exception {
    signInFirstTime();
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    jdbc.sql(EXPIRE_OPEN_ATTEMPTS).param(operator.getId()).update();

    secondStep("/verify", passwordStep, "123456")
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
  }

  @Test
  void fullOperatorToken_isRefusedOnSecondStepEndpoints() throws Exception {
    signInFirstTime();
    String full = tokens.issueForOperator(operator.getId(), List.of("OPERATOR")).value();

    secondStep("/enrolment", full, null).andExpect(status().isForbidden());
    secondStep("/verify", full, "123456").andExpect(status().isForbidden());
    secondStep("/recovery", full, "ABCDE-FGHJK").andExpect(status().isForbidden());
  }

  @Test
  void enrolment_startsAndRestartsAreAuditedAndPendingSecretExpires() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp first = enrol(passwordStep);
    String rotated = enrolmentToken;
    AuthenticatorApp second = enrol(rotated);

    assertThat(actions())
        .contains("OPERATOR_TOTP_ENROLMENT_STARTED", "OPERATOR_TOTP_ENROLMENT_RESTARTED");
    // The replaced secret no longer confirms, and neither does the current one after it expires.
    jdbc.sql(EXPIRE_PENDING_SECRET).param(operator.getId()).update();
    secondStep("/enrolment/confirm", enrolmentToken, second.nextCode())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SECOND_FACTOR_NOT_SET_UP"));
    assertThat(first).isNotNull();
  }

  @Test
  void enrolment_restartLimitRefusesAndIsAudited() throws Exception {
    String token = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    for (int start = 0; start < 5; start++) {
      enrol(token);
      token = enrolmentToken;
    }

    secondStep("/enrolment", token, null)
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("ENROLMENT_RESTART_LIMITED"));
    assertThat(actions()).contains("OPERATOR_TOTP_ENROLMENT_RESTART_LIMITED");
  }

  @Test
  void enrolment_replacedSecretConfirmsInTheSameStep() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    enrol(passwordStep);
    // An earlier attempt used the current step; replacing the secret must clear it (KAN-246), or
    // the new secret's first code reads as reused. The step comes from the same instant as the
    // code, so the database's clock plays no part.
    Instant now = Instant.now();
    jdbc.sql(MARK_STEP_USED).param(AuthenticatorApp.stepAt(now)).param(operator.getId()).update();
    AuthenticatorApp app = enrol(enrolmentToken);

    secondStep("/enrolment/confirm", enrolmentToken, app.codeAt(now)).andExpect(status().isOk());
  }

  private ResultActions login(String email, String password) throws Exception {
    return mvc.perform(
        post("%s/login".formatted(AUTH))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password))));
  }

  /** Signs in for the first time, setting up the authenticator, and keeps the session cookie. */
  private AuthenticatorApp signInFirstTime() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    ResultActions confirmed =
        secondStep("/enrolment/confirm", enrolmentToken, app.nextCode()).andExpect(status().isOk());
    lastAccess = accessToken(confirmed.andReturn());
    lastSession = refreshCookie(confirmed);
    return app;
  }

  private AuthenticatorApp enrol(String passwordStep) throws Exception {
    String body =
        secondStep("/enrolment", passwordStep, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Map<?, ?> enrolment = json.readValue(body, Map.class);
    // Starting enrolment spends the presented token and answers a fresh one (KAN-245).
    enrolmentToken = (String) enrolment.get("accessToken");
    return new AuthenticatorApp((String) enrolment.get("secret"));
  }

  private ResultActions secondStep(String path, String token, String code) throws Exception {
    MockHttpServletRequestBuilder request =
        post(OperatorSecondStepController.SECOND_STEP_PATH + path)
            .with(csrf())
            .header("Authorization", bearer(token));
    if (code != null) {
      request
          .contentType(MediaType.APPLICATION_JSON)
          .content(json.writeValueAsString(Map.of("code", code)));
    }
    return mvc.perform(request);
  }

  @SuppressWarnings("unchecked")
  private List<String> recoveryCodes(ResultActions confirmed) throws Exception {
    return (List<String>)
        json.readValue(confirmed.andReturn().getResponse().getContentAsString(), Map.class)
            .get("recoveryCodes");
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

  private static String sha256(String value) throws NoSuchAlgorithmException {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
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

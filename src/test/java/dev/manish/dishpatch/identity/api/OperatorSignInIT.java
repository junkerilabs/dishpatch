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
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorTotpEnrolmentRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.AuthenticatorApp;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.http.Cookie;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private Operator operator;
  private Cookie lastSession;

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
        secondStep("/enrolment/confirm", passwordStep, app.nextCode())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.recoveryCodes.length()").value(10))
            .andExpect(
                jsonPath("$.recoveryCodes[0]").value(matchesPattern("[2-9A-Z]{5}-[2-9A-Z]{5}")))
            .andReturn();

    String accessToken = accessToken(result);
    Map<?, ?> claims = claims(accessToken);
    assertThat(claims.get("aud")).isEqualTo("operator");
    assertThat(claims.get("sub")).isEqualTo(operator.getId().toString());
    assertThat(claims.get("roles")).isEqualTo(List.of("OPERATOR"));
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
    String secret =
        (String)
            json.readValue(
                    secondStep("/enrolment", passwordStep, null)
                        .andExpect(jsonPath("$.otpauthUri").value(startsWith("otpauth://totp/")))
                        .andExpect(jsonPath("$.qrCode").value(startsWith("data:image/png;base64,")))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                    Map.class)
                .get("secret");
    List<String> codes =
        recoveryCodes(
            secondStep(
                "/enrolment/confirm", passwordStep, new AuthenticatorApp(secret).nextCode()));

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
  void enrolment_startedTwiceAtOnce_keepsOneAuthenticator() throws Exception {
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
      for (Future<Integer> answer : answers) {
        assertThat(answer.get()).isEqualTo(HttpStatus.OK.value());
      }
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

    secondStep("/verify", passwordStep, code)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_SECOND_FACTOR_CODE"));
    secondStep("/enrolment", passwordStep, null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SECOND_FACTOR_ALREADY_SET_UP"));
    assertThat(actions()).contains("OPERATOR_SECOND_FACTOR_ALREADY_SET_UP");
    secondStep("/enrolment/confirm", passwordStep, app.nextCode()).andExpect(status().isConflict());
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
        recoveryCodes(secondStep("/enrolment/confirm", passwordStep, app.nextCode()));

    String next = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    String typed = codes.get(3).toLowerCase().replace("-", "");
    secondStep("/recovery", next, typed)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.recoveryCodesLeft").value(9))
        .andExpect(jsonPath("$.accessToken").isString());

    secondStep("/recovery", next, codes.get(3))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_SECOND_FACTOR_CODE"));
    assertThat(actions()).contains("OPERATOR_RECOVERY_CODE_USED", "OPERATOR_RECOVERY_CODE_FAILED");
  }

  @Test
  void reset_byAnotherOperator_endsSessionsAndRequiresSetUpAgain() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    Cookie session =
        refreshCookie(
            secondStep("/enrolment/confirm", passwordStep, enrol(passwordStep).nextCode()));
    UUID colleague = UUID.randomUUID();
    String colleagueToken = tokens.issueForOperator(colleague, List.of("OPERATOR")).value();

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
    String own = tokens.issueForOperator(operator.getId(), List.of("OPERATOR")).value();

    mvc.perform(
            delete("/api/v1/platform/operators/{id}/totp", operator.getId())
                .with(csrf())
                .header("Authorization", bearer(own)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("OWN_SECOND_FACTOR_RESET"));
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
    signInFirstTime();
    Cookie cookie = lastSession;
    jdbc.sql("update platform_operators set locked_until = ? where id = ?")
        .param(OffsetDateTime.now(ZoneOffset.UTC).plusHours(1))
        .param(operator.getId())
        .update();

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void recover_completionRefused_doesNotBurnTheRecoveryCode() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    List<String> codes =
        recoveryCodes(secondStep("/enrolment/confirm", passwordStep, app.nextCode()));
    String next = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());

    // Disable the operator in a transaction that stays open: the recovery request passes its
    // first check, waits on the operator row, and only then learns the account is disabled.
    // Spending the code and finishing are one transaction, so the refusal un-spends it (KAN-247).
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
    final java.util.concurrent.CompletableFuture<Integer> recovery =
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
          try {
            return secondStep("/recovery", next, codes.get(0))
                .andReturn()
                .getResponse()
                .getStatus();
          } catch (Exception e) {
            throw new IllegalStateException(e);
          }
        });
    // Wait until the recovery request is actually waiting on the operator row lock.
    await()
        .atMost(java.time.Duration.ofSeconds(10))
        .until(() ->
            jdbc.sql(
                        "select count(*) from pg_stat_activity"
                            + " where wait_event_type = 'Lock' and pid <> pg_backend_pid()")
                    .query(Integer.class)
                    .single()
                > 0);
    release.countDown();
    disabler.join();
    assertThat(recovery.get()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    assertThat(actions()).doesNotContain("OPERATOR_RECOVERY_CODE_USED");

    jdbc.sql("update platform_operators set status = 'ACTIVE' where id = ?")
        .param(operator.getId())
        .update();
    String again = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    secondStep("/recovery", again, codes.get(0))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.recoveryCodesLeft").value(9));
  }

  @Test
  void regenerateRecoveryCodes_invalidatesOldCodesAndIsAudited() throws Exception {
    String passwordStep = accessToken(login(operator.getEmail(), OPERATOR_PASSWORD).andReturn());
    AuthenticatorApp app = enrol(passwordStep);
    List<String> oldCodes =
        recoveryCodes(secondStep("/enrolment/confirm", passwordStep, app.nextCode()));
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
    String colleague = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();
    String own = tokens.issueForOperator(operator.getId(), List.of("OPERATOR")).value();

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
    secondStep("/verify", reset, app.nextCode()).andExpect(status().isOk());
    assertThat(actions())
        .contains(
            "OPERATOR_DISABLED",
            "OPERATOR_ENABLED",
            "OPERATOR_SESSIONS_REVOKED",
            "OPERATOR_UNLOCKED",
            "OPERATOR_PASSWORD_RESET");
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
    secondStep("/verify", next, app.nextCode()).andExpect(status().isOk());
    assertThat(actions()).contains("OPERATOR_PASSWORD_CHANGED");
  }

  private ResultActions lifecycle(String token, String action) throws Exception {
    return mvc.perform(
        post("/api/v1/platform/operators/{id}" + action, operator.getId())
            .with(csrf())
            .header("Authorization", bearer(token)));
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
    lastSession =
        refreshCookie(
            secondStep("/enrolment/confirm", passwordStep, app.nextCode())
                .andExpect(status().isOk()));
    return app;
  }

  private AuthenticatorApp enrol(String passwordStep) throws Exception {
    String body =
        secondStep("/enrolment", passwordStep, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return new AuthenticatorApp((String) json.readValue(body, Map.class).get("secret"));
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

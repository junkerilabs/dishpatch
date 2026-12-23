package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.Mailbox.html;
import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.StorefrontDomains;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Forgot, reset and change password through the whole filter chain against Postgres, with the
 * emails sent by the real side-effect tasks to an in-process SMTP server.
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PasswordResetIT {

  private static final Pattern TOKEN = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @RegisterExtension
  static final GreenMailExtension SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private final String email = TestData.email();
  private final String password = TestData.password();
  private final String newPassword = TestData.password();

  private JdbcClient jdbc;
  private String slug;
  private UUID tenantId;

  @DynamicPropertySource
  static void smtp(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "127.0.0.1");
    registry.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
  }

  @BeforeEach
  void setUp() throws Exception {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
    SMTP.purgeEmailFromAllMailboxes();
    jdbc = JdbcClient.create(dataSource);
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  @Test
  void forgotThenReset_setsNewPassword_endsSessions_andConfirmsByEmail() throws Exception {
    saveUser();
    Cookie session = refreshCookie(login(password).andExpect(status().isOk()).andReturn());

    forgot(email).andExpect(status().isAccepted());
    MimeMessage resetMail = awaitMail("Reset your password");
    String link = text(resetMail);
    assertThat(link).contains("http://localhost:5173/reset-password?token=");
    assertThat(html(resetMail)).contains("Choose a new password");
    String token = token(link);

    reset(token, newPassword).andExpect(status().isNoContent());

    login(password).andExpect(status().isUnauthorized());
    login(newPassword).andExpect(status().isOk());
    refresh(session).andExpect(status().isUnauthorized());
    assertThat(text(awaitMail("Your password was changed"))).contains("was just changed");
  }

  @Test
  void forgot_verifiedRestaurantDomain_linksToItsStorefront() throws Exception {
    String verified = TestData.domain();
    String unverified = TestData.domain();
    Instant now = Instant.now();
    StorefrontDomains.add(jdbc, tenantId, unverified, null);
    StorefrontDomains.add(jdbc, tenantId, verified, now.minusSeconds(60));
    StorefrontDomains.add(jdbc, tenantId, TestData.domain(), now);
    saveUser();

    forgot(email).andExpect(status().isAccepted());
    String link = text(awaitMail("Reset your password"));

    assertThat(link)
        .contains("https://%s/reset-password?token=".formatted(verified))
        .doesNotContain("localhost:5173")
        .doesNotContain(unverified);
    reset(token(link), newPassword).andExpect(status().isNoContent());
  }

  @Test
  void reset_tokenUsedTwice_isRefusedTheSecondTime() throws Exception {
    saveUser();
    forgot(email).andExpect(status().isAccepted());
    String token = token(text(awaitMail("Reset your password")));

    reset(token, newPassword).andExpect(status().isNoContent());
    reset(token, TestData.password())
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    login(newPassword).andExpect(status().isOk());
  }

  @Test
  void reset_passwordRefusedByPolicy_leavesTheTokenUsable() throws Exception {
    saveUser();
    forgot(email).andExpect(status().isAccepted());
    String token = token(text(awaitMail("Reset your password")));

    reset(token, "short")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PASSWORD_TOO_SHORT"));
    reset(token, newPassword).andExpect(status().isNoContent());
  }

  @Test
  void reset_expiredOrUnknownToken_isRefused() throws Exception {
    User user = saveUser();
    String expired = TestData.secret("", 43);
    jdbc.sql(
            "insert into password_reset_tokens (id, tenant_id, user_id, token_hash, expires_at)"
                + " values (?, ?, ?, ?, ?)")
        .params(
            UUID.randomUUID(),
            tenantId,
            user.getId(),
            sha256(expired),
            OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1))
        .update();

    reset(expired, newPassword)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    reset(TestData.secret("", 43), newPassword)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    login(password).andExpect(status().isOk());
  }

  @Test
  void forgot_unknownEmail_answersLikeKnownEmail_andSendsNothing() throws Exception {
    saveUser();

    MvcResult unknown = forgot(TestData.email()).andExpect(status().isAccepted()).andReturn();
    MvcResult known = forgot(email).andExpect(status().isAccepted()).andReturn();

    assertThat(unknown.getResponse().getContentAsString())
        .isEqualTo(known.getResponse().getContentAsString())
        .isEmpty();
    awaitMail("Reset your password");
    assertThat(SMTP.getReceivedMessages())
        .extracting(m -> m.getAllRecipients()[0].toString())
        .containsExactly(email);
  }

  @Test
  void forgot_afterTheHourlyLimit_schedulesNoEmail() throws Exception {
    User user = saveUser();
    for (int i = 0; i < 3; i++) {
      jdbc.sql(
              "insert into password_reset_email_requests (id, tenant_id, user_id) values (?, ?, ?)")
          .params(UUID.randomUUID(), tenantId, user.getId())
          .update();
    }

    forgot(email).andExpect(status().isAccepted());

    assertThat(
            jdbc.sql(
                    "select count(*) from scheduled_tasks"
                        + " where task_name = 'identity-password-reset-email'"
                        + " and task_instance like ?")
                .param(user.getId() + "@%")
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void forgot_concurrentRequests_respectTheHourlyCap() throws Exception {
    User user = saveUser();
    var pool = Executors.newFixedThreadPool(10);
    try {
      var calls =
          java.util.stream.IntStream.range(0, 10)
              .mapToObj(i ->
                  (Callable<Integer>) () -> forgot(email).andReturn().getResponse().getStatus())
              .toList();
      for (var future : pool.invokeAll(calls)) {
        assertThat(future.get()).isEqualTo(202);
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(
            jdbc.sql("select count(*) from password_reset_email_requests where user_id = ?")
                .param(user.getId())
                .query(Long.class)
                .single())
        .isEqualTo(3);
  }

  @Test
  void forgot_doesNotInvalidatePendingInvitation() throws Exception {
    User user = saveUser();
    String invitation = invitationToken(user);

    forgot(email).andExpect(status().isAccepted());
    awaitMail("Reset your password");

    // The invitation link still works after the reset email was issued (KAN-251).
    reset(invitation, newPassword).andExpect(status().isNoContent());
    login(newPassword).andExpect(status().isOk());
  }

  @Test
  void resetThroughTheForgotLink_endsThePendingInvitationLinkToo() throws Exception {
    User user = saveUser();
    String invitation = invitationToken(user);
    forgot(email).andExpect(status().isAccepted());
    String resetLink = token(text(awaitMail("Reset your password")));

    reset(resetLink, newPassword).andExpect(status().isNoContent());

    // The password changed, so the invitation link must not set another one (KAN-251).
    reset(invitation, TestData.password())
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    login(newPassword).andExpect(status().isOk());
  }

  @Test
  void passwordSetThroughTheInvitation_endsThePendingResetLinkToo() throws Exception {
    User user = saveUser();
    forgot(email).andExpect(status().isAccepted());
    String resetLink = token(text(awaitMail("Reset your password")));
    String invitation = invitationToken(user);

    reset(invitation, newPassword).andExpect(status().isNoContent());

    reset(resetLink, TestData.password())
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    login(newPassword).andExpect(status().isOk());
  }

  /** Stores a pending invitation link for the user, as the invitation email would. */
  private String invitationToken(User user) throws Exception {
    String invitation = TestData.secret("", 43);
    jdbc.sql(
            """
            insert into password_reset_tokens (id, tenant_id, user_id, token_hash, expires_at,
                purpose) values (?, ?, ?, ?, ?, 'INVITATION')\
            """)
        .params(
            UUID.randomUUID(),
            tenantId,
            user.getId(),
            sha256(invitation),
            OffsetDateTime.now(ZoneOffset.UTC).plusDays(7))
        .update();
    return invitation;
  }

  @Test
  void changePassword_wrongCurrentPassword_isRefused() throws Exception {
    saveUser();
    String accessToken = accessToken(login(password).andReturn());

    change(accessToken, TestData.password(), newPassword)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_INCORRECT"));
    login(password).andExpect(status().isOk());
  }

  @Test
  void changePassword_keepsThisBrowserSignedIn_endsOtherSessions_andConfirms() throws Exception {
    saveUser();
    MvcResult laptop = login(password).andReturn();
    Cookie phone = refreshCookie(login(password).andReturn());

    MvcResult changed =
        change(accessToken(laptop), password, newPassword)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andReturn();

    refresh(phone).andExpect(status().isUnauthorized());
    refresh(refreshCookie(laptop)).andExpect(status().isUnauthorized());
    refresh(refreshCookie(changed)).andExpect(status().isOk());
    login(newPassword).andExpect(status().isOk());
    awaitMail("Your password was changed");
  }

  @Test
  void changePassword_afterTheAccountWasDisabled_isRefusedAndChangesNothing() throws Exception {
    User user = saveUser();
    String accessToken = accessToken(login(password).andReturn());
    jdbc.sql("update users set status = 'DISABLED' where id = ?").param(user.getId()).update();

    // The access token is refused at once, before the change is tried (KAN-249).
    change(accessToken, password, newPassword)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_OUTDATED"));
    jdbc.sql("update users set status = 'ACTIVE' where id = ?").param(user.getId()).update();
    login(password).andExpect(status().isOk());
  }

  @Test
  void changePassword_withoutAccessToken_isUnauthorized() throws Exception {
    mvc.perform(
            post("/api/v1/auth/password/change")
                .with(csrf())
                .header("X-Tenant", slug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of("currentPassword", password, "newPassword", newPassword))))
        .andExpect(status().isUnauthorized());
  }

  private ResultActions forgot(String address) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/password/forgot")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", address))));
  }

  private ResultActions reset(String token, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/password/reset")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token, "password", password))));
  }

  private ResultActions change(String accessToken, String current, String next) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/password/change")
            .header("X-Tenant", slug)
            .header("Authorization", "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(Map.of("currentPassword", current, "newPassword", next))));
  }

  private ResultActions login(String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password))));
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/refresh").header("X-Tenant", slug).cookie(cookie).with(csrf()));
  }

  private User saveUser() {
    return asTenant(
        () -> users.save(new User(email, passwordEncoder.encode(password), "Ana", Role.CUSTOMER)));
  }

  /** Runs repository work for the test's tenant, which the repositories require to be bound. */
  @SuppressWarnings("try")
  private <T> T asTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }

  private String accessToken(MvcResult result) throws Exception {
    return (String)
        json.readValue(result.getResponse().getContentAsString(), Map.class).get("accessToken");
  }

  private static Cookie refreshCookie(MvcResult result) {
    return result.getResponse().getCookie(SignInController.REFRESH_COOKIE);
  }

  private MimeMessage awaitMail(String subject) {
    return new Mailbox(SMTP).await(subject, email);
  }

  private static String token(String text) {
    return Mailbox.find(TOKEN, text);
  }

  private static String sha256(String value) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
  }
}

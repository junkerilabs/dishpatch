package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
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
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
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

  private static final String PASSWORD = "correct horse battery";
  private static final String NEW_PASSWORD = "a brand new passphrase";
  private static final Pattern TOKEN = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");
  private static final Duration WAIT = Duration.ofSeconds(20);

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

  private JdbcClient jdbc;
  private String slug;
  private UUID tenantId;
  private String email;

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
    email = "ana-" + UUID.randomUUID() + "@example.com";
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  @Test
  void forgotThenReset_setsNewPassword_endsSessions_andConfirmsByEmail() throws Exception {
    saveUser();
    Cookie session = refreshCookie(login(PASSWORD).andExpect(status().isOk()).andReturn());

    forgot(email).andExpect(status().isAccepted());
    MimeMessage resetMail = awaitMail("Reset your password");
    String link = text(resetMail);
    assertThat(link).contains("http://localhost:5173/reset-password?token=");
    assertThat(html(resetMail)).contains("Choose a new password");
    String token = token(link);

    reset(token, NEW_PASSWORD).andExpect(status().isNoContent());

    login(PASSWORD).andExpect(status().isUnauthorized());
    login(NEW_PASSWORD).andExpect(status().isOk());
    refresh(session).andExpect(status().isUnauthorized());
    assertThat(text(awaitMail("Your password was changed"))).contains("was just changed");
  }

  @Test
  void reset_tokenUsedTwice_isRefusedTheSecondTime() throws Exception {
    saveUser();
    forgot(email).andExpect(status().isAccepted());
    String token = token(text(awaitMail("Reset your password")));

    reset(token, NEW_PASSWORD).andExpect(status().isNoContent());
    reset(token, "yet another passphrase")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    login(NEW_PASSWORD).andExpect(status().isOk());
  }

  @Test
  void reset_passwordRefusedByPolicy_leavesTheTokenUsable() throws Exception {
    saveUser();
    forgot(email).andExpect(status().isAccepted());
    String token = token(text(awaitMail("Reset your password")));

    reset(token, "short")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PASSWORD_TOO_SHORT"));
    reset(token, NEW_PASSWORD).andExpect(status().isNoContent());
  }

  @Test
  void reset_expiredOrUnknownToken_isRefused() throws Exception {
    User user = saveUser();
    String expired = "expired-token-value-0000000000000000000000";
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

    reset(expired, NEW_PASSWORD)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    reset("no-such-token", NEW_PASSWORD)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    login(PASSWORD).andExpect(status().isOk());
  }

  @Test
  void forgot_unknownEmail_answersLikeKnownEmail_andSendsNothing() throws Exception {
    saveUser();

    MvcResult unknown =
        forgot("nobody-" + UUID.randomUUID() + "@example.com")
            .andExpect(status().isAccepted())
            .andReturn();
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
              "insert into password_reset_tokens (id, tenant_id, user_id, token_hash, expires_at,"
                  + " used_at) values (?, ?, ?, ?, ?, ?)")
          .params(
              UUID.randomUUID(),
              tenantId,
              user.getId(),
              sha256("spent-" + UUID.randomUUID()),
              OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(30),
              OffsetDateTime.now(ZoneOffset.UTC))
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
  void changePassword_wrongCurrentPassword_isRefused() throws Exception {
    saveUser();
    String accessToken = accessToken(login(PASSWORD).andReturn());

    change(accessToken, "not my password", NEW_PASSWORD)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_INCORRECT"));
    login(PASSWORD).andExpect(status().isOk());
  }

  @Test
  void changePassword_keepsThisBrowserSignedIn_endsOtherSessions_andConfirms() throws Exception {
    saveUser();
    MvcResult laptop = login(PASSWORD).andReturn();
    Cookie phone = refreshCookie(login(PASSWORD).andReturn());

    MvcResult changed =
        change(accessToken(laptop), PASSWORD, NEW_PASSWORD)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andReturn();

    refresh(phone).andExpect(status().isUnauthorized());
    refresh(refreshCookie(laptop)).andExpect(status().isUnauthorized());
    refresh(refreshCookie(changed)).andExpect(status().isOk());
    login(NEW_PASSWORD).andExpect(status().isOk());
    awaitMail("Your password was changed");
  }

  @Test
  void changePassword_afterTheAccountWasDisabled_isRefusedAndChangesNothing() throws Exception {
    User user = saveUser();
    String accessToken = accessToken(login(PASSWORD).andReturn());
    jdbc.sql("update users set status = 'DISABLED' where id = ?").param(user.getId()).update();

    change(accessToken, PASSWORD, NEW_PASSWORD)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    jdbc.sql("update users set status = 'ACTIVE' where id = ?").param(user.getId()).update();
    login(PASSWORD).andExpect(status().isOk());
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
                        Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))))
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
        () -> users.save(new User(email, passwordEncoder.encode(PASSWORD), "Ana", Role.CUSTOMER)));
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

  private static MimeMessage awaitMail(String subject) {
    return await()
        .atMost(WAIT)
        .until(
            () ->
                Arrays.stream(SMTP.getReceivedMessages())
                    .filter(m -> subject.equals(subjectOf(m)))
                    .findFirst(),
            Optional::isPresent)
        .orElseThrow();
  }

  private static String subjectOf(MimeMessage message) {
    try {
      return message.getSubject();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String token(String text) {
    Matcher matcher = TOKEN.matcher(text);
    assertThat(matcher.find()).as("reset link in %s", text).isTrue();
    return matcher.group(1);
  }

  private static String text(MimeMessage message) throws Exception {
    return part(message, "text/plain");
  }

  private static String html(MimeMessage message) throws Exception {
    return part(message, "text/html");
  }

  private static String part(Part part, String contentType) throws Exception {
    if (part.isMimeType(contentType)) {
      return (String) part.getContent();
    }
    if (part.getContent() instanceof Multipart multipart) {
      for (int i = 0; i < multipart.getCount(); i++) {
        BodyPart child = multipart.getBodyPart(i);
        String found = part(child, contentType);
        if (!found.isEmpty()) {
          return found;
        }
      }
    }
    return "";
  }

  private static String sha256(String value) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
  }
}

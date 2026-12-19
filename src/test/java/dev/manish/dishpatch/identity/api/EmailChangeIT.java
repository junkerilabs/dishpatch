package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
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
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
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
import org.springframework.http.HttpHeaders;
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
 * Changing the sign-in email with a confirmation link (KAN-63), through the whole filter chain
 * against Postgres, with the emails sent by the real side-effect tasks to an in-process SMTP
 * server.
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class EmailChangeIT {

  private static final String PASSWORD = "correct horse battery";
  private static final Pattern TOKEN = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");
  private static final Duration WAIT = Duration.ofSeconds(20);
  private static final String CONFIRM_SUBJECT = "Confirm your new email address";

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
  private String oldEmail;
  private String newEmail;
  private User ana;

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
    oldEmail = "ana-" + UUID.randomUUID() + "@example.com";
    newEmail = "ana.lima-" + UUID.randomUUID() + "@example.com";
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
    ana = saveUser(oldEmail);
  }

  @Test
  void requestThenConfirm_switchesTheEmail_endsSessions_andTellsTheOldAddress() throws Exception {
    MvcResult signedIn = login(oldEmail).andExpect(status().isOk()).andReturn();

    requestChange(accessToken(signedIn), "Ana.Lima" + newEmail.substring(8), PASSWORD)
        .andExpect(status().isAccepted())
        .andExpect(matchesContract());
    MimeMessage confirmation = awaitMail(CONFIRM_SUBJECT, newEmail);
    String link = text(confirmation);
    assertThat(link).contains("http://localhost:5173/confirm-email?token=");
    assertThat(html(confirmation)).contains("Confirm this address");
    String token = token(link);
    assertThat(storedTokenHash()).isEqualTo(sha256(token));
    login(oldEmail).andExpect(status().isOk());

    confirm(token).andExpect(status().isNoContent()).andExpect(matchesContract());

    login(oldEmail).andExpect(status().isUnauthorized());
    login(newEmail).andExpect(status().isOk());
    refresh(refreshCookie(signedIn)).andExpect(status().isUnauthorized());
    assertThat(text(awaitMail("Your sign-in email was changed", oldEmail)))
        .contains("signs in with a different email address");
    assertThat(
            jdbc.sql("select email_verified_at is not null from users where id = ?")
                .param(ana.getId())
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThat(
            jdbc.sql("select count(*) from audit_events where tenant_id = ? and action = ?")
                .params(tenantId, "EMAIL_CHANGED")
                .query(Integer.class)
                .single())
        .isOne();
  }

  @Test
  void confirm_linkUsedTwice_isRefusedTheSecondTime() throws Exception {
    String token = requestAndAwaitToken();

    confirm(token).andExpect(status().isNoContent());
    confirm(token)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_EMAIL_CHANGE_TOKEN"))
        .andExpect(matchesContract());
  }

  @Test
  void confirm_afterNewerRequest_onlyTheNewestLinkWorks() throws Exception {
    String first = requestAndAwaitToken();
    SMTP.purgeEmailFromAllMailboxes();
    String second = requestAndAwaitToken();

    confirm(first).andExpect(status().isUnprocessableContent());
    confirm(second).andExpect(status().isNoContent());
  }

  @Test
  void confirm_expiredLink_isRefused() throws Exception {
    String token = requestAndAwaitToken();
    jdbc.sql("update email_changes set expires_at = now() - interval '1 minute' where user_id = ?")
        .param(ana.getId())
        .update();

    confirm(token).andExpect(status().isUnprocessableContent());
    login(oldEmail).andExpect(status().isOk());
  }

  @Test
  void confirm_whenTheAddressWasTakenMeanwhile_isRefused() throws Exception {
    String token = requestAndAwaitToken();
    saveUser(newEmail);

    confirm(token)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_EMAIL_CHANGE_TOKEN"));
    login(oldEmail).andExpect(status().isOk());
  }

  @Test
  void request_withTheWrongPassword_isRefusedAndStoresNothing() throws Exception {
    requestChange(accessToken(login(oldEmail).andReturn()), newEmail, "wrong password")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_INCORRECT"))
        .andExpect(matchesContract());

    assertThat(pendingChanges()).isZero();
  }

  @Test
  void request_forTheCurrentAddress_isRefused() throws Exception {
    requestChange(accessToken(login(oldEmail).andReturn()), oldEmail.toUpperCase(), PASSWORD)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("EMAIL_UNCHANGED"));
  }

  @Test
  void request_forAnAddressWithAnAccount_answersTheSameAndSendsNothing() throws Exception {
    saveUser(newEmail);

    requestChange(accessToken(login(oldEmail).andReturn()), newEmail, PASSWORD)
        .andExpect(status().isAccepted());

    assertThat(pendingChanges()).isZero();
  }

  @Test
  void request_withoutSigningIn_isRefused() throws Exception {
    mvc.perform(
            post("/api/v1/me/email")
                .with(csrf())
                .header("X-Tenant", slug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of("newEmail", newEmail, "currentPassword", PASSWORD))))
        .andExpect(status().isUnauthorized());
  }

  private String requestAndAwaitToken() throws Exception {
    requestChange(accessToken(login(oldEmail).andReturn()), newEmail, PASSWORD)
        .andExpect(status().isAccepted());
    return token(text(awaitMail(CONFIRM_SUBJECT, newEmail)));
  }

  private ResultActions requestChange(String accessToken, String address, String password)
      throws Exception {
    return mvc.perform(
        post("/api/v1/me/email")
            .with(csrf())
            .header("X-Tenant", slug)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(Map.of("newEmail", address, "currentPassword", password))));
  }

  private ResultActions confirm(String token) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/email/confirm")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token))));
  }

  private ResultActions login(String address) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", address, "password", PASSWORD))));
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/refresh").header("X-Tenant", slug).cookie(cookie).with(csrf()));
  }

  private int pendingChanges() {
    return jdbc.sql("select count(*) from email_changes where user_id = ?")
        .param(ana.getId())
        .query(Integer.class)
        .single();
  }

  private String storedTokenHash() {
    return jdbc.sql("select token_hash from email_changes where user_id = ? and used_at is null")
        .param(ana.getId())
        .query(String.class)
        .single();
  }

  private User saveUser(String address) {
    return asTenant(() ->
        users.save(new User(address, passwordEncoder.encode(PASSWORD), "Ana", Role.CUSTOMER)));
  }

  /** Runs repository work for the test's tenant, which the repositories require to be bound. */
  @SuppressWarnings("try")
  private <T> T asTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }

  private String accessToken(MvcResult result) throws Exception {
    return json.readTree(result.getResponse().getContentAsString()).get("accessToken").asString();
  }

  private static Cookie refreshCookie(MvcResult result) {
    return result.getResponse().getCookie(SignInController.REFRESH_COOKIE);
  }

  private static MimeMessage awaitMail(String subject, String recipient) {
    return await()
        .atMost(WAIT)
        .until(
            () ->
                Arrays.stream(SMTP.getReceivedMessages())
                    .filter(m -> subject.equals(subjectOf(m)) && recipient.equals(to(m)))
                    .reduce((earlier, later) -> later),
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

  private static String to(MimeMessage message) {
    try {
      return ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[0]).getAddress();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String token(String text) {
    Matcher matcher = TOKEN.matcher(text);
    assertThat(matcher.find()).as("confirmation link in %s", text).isTrue();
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
        String found = part(multipart.getBodyPart(i), contentType);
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

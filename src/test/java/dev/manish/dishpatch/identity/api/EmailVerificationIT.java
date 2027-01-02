package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UnverifiedAccountRows;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.StorefrontDomains;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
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
 * Email verification of customer accounts through the whole filter chain against Postgres, with the
 * emails sent by the real side-effect tasks to an in-process SMTP server (KAN-241).
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class EmailVerificationIT {

  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");
  private static final String VERIFY_SUBJECT = "Confirm your email address";
  private static final String EXISTS_SUBJECT = "Someone tried to sign up with your email";

  @RegisterExtension
  static final GreenMailExtension SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordResetTokenRepository resetTokens;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private UnverifiedAccountRows unverifiedAccounts;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private final String email = TestData.email();
  private final String password = TestData.password();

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
    jdbc = JdbcClient.create(dataSource);
    // An earlier test's email can still be on its way, such as the notice after a password reset;
    // let it go out before the mailbox is emptied, so it can't land in this test.
    Awaitility.await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () ->
                jdbc.sql(
                        "select count(*) from scheduled_tasks where task_name like"
                            + " 'identity-%-email'")
                    .query(Long.class)
                    .single(),
            pending -> pending == 0);
    SMTP.purgeEmailFromAllMailboxes();
    slug = "t-%s".formatted(UUID.randomUUID());
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  @Test
  void signUp_mailsTheLink_andOnlyTheConfirmedCustomerSavesAddresses() throws Exception {
    register(email, password).andExpect(status().isAccepted());
    MvcResult signedIn = login(email, password).andExpect(status().isOk()).andReturn();
    addresses(accessToken(signedIn))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

    String link = text(awaitMail(VERIFY_SUBJECT, email));
    assertThat(link).contains("http://localhost:5173/verify-email?token=");
    verify(Mailbox.find(TOKEN_PARAM, link)).andExpect(status().isNoContent());

    MvcResult refreshed = refresh(refreshCookie(signedIn)).andExpect(status().isOk()).andReturn();
    addresses(accessToken(refreshed)).andExpect(status().isOk());
    addresses(accessToken(login(email, password).andReturn())).andExpect(status().isOk());
    assertThat(userByEmail().getEmailVerifiedAt()).isPresent();
    assertThat(auditActions(userByEmail().getId())).contains("EMAIL_VERIFIED");
  }

  @Test
  void signUp_verifiedRestaurantDomain_linksToItsStorefront() throws Exception {
    String domain = TestData.domain();
    StorefrontDomains.add(jdbc, tenantId, domain, Instant.now());

    register(email, password).andExpect(status().isAccepted());

    String link = text(awaitMail(VERIFY_SUBJECT, email));
    assertThat(link)
        .contains("https://%s/verify-email?".formatted(domain))
        .doesNotContain("localhost:5173");
    verify(Mailbox.find(TOKEN_PARAM, link)).andExpect(status().isNoContent());
  }

  @Test
  void signUp_takenEmail_answersTheSame_changesNothing_andMailsOnlyTheOwner() throws Exception {
    final User owner = saveVerifiedCustomer();
    String otherEmail = TestData.email();

    String taken =
        register(email, TestData.password()).andReturn().getResponse().getContentAsString();
    String fresh = register(otherEmail, password).andReturn().getResponse().getContentAsString();

    assertThat(taken).isEqualTo(fresh).isEmpty();
    String notice = text(awaitMail(EXISTS_SUBJECT, email));
    assertThat(notice).contains("http://localhost:5173/reset-password?token=");
    awaitMail(VERIFY_SUBJECT, otherEmail);
    assertThat(Arrays.stream(SMTP.getReceivedMessages()).map(EmailVerificationIT::to))
        .containsExactlyInAnyOrder(email, otherEmail);
    assertThat(
            jdbc.sql("select count(*) from users where tenant_id = ? and email = ?")
                .params(tenantId, email)
                .query(Long.class)
                .single())
        .isOne();
    login(email, password).andExpect(status().isOk());
    assertThat(auditActions(owner.getId())).contains("DUPLICATE_SIGN_UP");
  }

  @Test
  void signUp_takenEmail_afterTheHourlyLimit_schedulesNoNotice() throws Exception {
    User owner = saveVerifiedCustomer();
    for (int i = 0; i < 3; i++) {
      asTenant(() ->
          resetTokens.save(
              new PasswordResetToken(
                  owner.getId(), TestData.hex(64), Instant.now().plus(Duration.ofMinutes(30)))));
    }

    register(email, TestData.password()).andExpect(status().isAccepted());

    assertThat(
            jdbc.sql(
                    """
                    select count(*) from scheduled_tasks
                    where task_name = 'identity-account-exists-email' and task_instance like ?
                    """)
                .param("%s@%%".formatted(owner.getId()))
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void forgotPassword_letsTheRealOwnerClaimAnAccountSomeoneElseSignedUpWith() throws Exception {
    register(email, password).andExpect(status().isAccepted());
    MvcResult squatter = login(email, password).andExpect(status().isOk()).andReturn();
    // The squatter also asks to move the account to an address they hold.
    String squattersAddress = TestData.email();
    changeEmail(accessToken(squatter), squattersAddress).andExpect(status().isAccepted());
    String moveLink = text(awaitMail("Confirm your new email address", squattersAddress));
    String ownersPassword = TestData.password();

    forgot(email).andExpect(status().isAccepted());
    String link = text(awaitMail("Reset your password", email));
    reset(Mailbox.find(TOKEN_PARAM, link), ownersPassword).andExpect(status().isNoContent());

    refresh(refreshCookie(squatter)).andExpect(status().isUnauthorized());
    login(email, password).andExpect(status().isUnauthorized());
    confirmEmailChange(Mailbox.find(TOKEN_PARAM, moveLink))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_EMAIL_CHANGE_TOKEN"));
    addresses(accessToken(login(email, ownersPassword).andExpect(status().isOk()).andReturn()))
        .andExpect(status().isOk());
    assertThat(userByEmail().getEmailVerifiedAt()).isPresent();
  }

  @Test
  void verify_keepsResetLinkSentMeanwhileWorking() throws Exception {
    register(email, password).andExpect(status().isAccepted());
    awaitMail(VERIFY_SUBJECT, email);
    String accessToken = accessToken(login(email, password).andReturn());
    forgot(email).andExpect(status().isAccepted());
    final String reset = Mailbox.find(TOKEN_PARAM, text(awaitMail("Reset your password", email)));
    resend(accessToken).andExpect(status().isAccepted());
    awaitMailCount(3);
    String verification = Mailbox.find(TOKEN_PARAM, text(awaitMail(VERIFY_SUBJECT, email)));

    verify(verification).andExpect(status().isNoContent());

    String newPassword = TestData.password();
    reset(reset, newPassword).andExpect(status().isNoContent());
    login(email, newPassword).andExpect(status().isOk());
  }

  @Test
  void verificationLink_setsNoPassword_andResetLinkConfirmsNoAddress() throws Exception {
    register(email, password).andExpect(status().isAccepted());
    String verification = Mailbox.find(TOKEN_PARAM, text(awaitMail(VERIFY_SUBJECT, email)));
    forgot(email).andExpect(status().isAccepted());
    String reset = Mailbox.find(TOKEN_PARAM, text(awaitMail("Reset your password", email)));

    reset(verification, TestData.password())
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
    verify(reset)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_VERIFICATION_TOKEN"));

    login(email, password).andExpect(status().isOk());
    assertThat(userByEmail().getEmailVerifiedAt()).isEmpty();
    // Neither refusal spent the link.
    verify(verification).andExpect(status().isNoContent());
    reset(reset, TestData.password()).andExpect(status().isNoContent());
  }

  @Test
  void resend_mailsUnconfirmedUser_andNothingOnceConfirmed() throws Exception {
    register(email, password).andExpect(status().isAccepted());
    String first = Mailbox.find(TOKEN_PARAM, text(awaitMail(VERIFY_SUBJECT, email)));
    String accessToken = accessToken(login(email, password).andReturn());

    resend(accessToken).andExpect(status().isAccepted());
    awaitMailCount(2);
    verify(first).andExpect(status().isNoContent());
    resend(accessToken).andExpect(status().isAccepted());

    Awaitility.await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(3))
        .until(() -> SMTP.getReceivedMessages().length == 2);
  }

  @Test
  void verify_expiredOrUnknownToken_isRefused() throws Exception {
    User user = saveUnverifiedCustomer(email, Instant.now());
    String expired = TestData.secret("", 43);
    String expiredHash = sha256(expired);
    asTenant(() ->
        resetTokens.save(
            new PasswordResetToken(
                user.getId(),
                expiredHash,
                Instant.now().minusSeconds(60),
                PasswordResetTokenPurpose.VERIFICATION)));

    for (String token : new String[] {expired, TestData.secret("", 43)}) {
      verify(token)
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("INVALID_VERIFICATION_TOKEN"));
    }
    assertThat(userByEmail().getEmailVerifiedAt()).isEmpty();
  }

  @Test
  void expiry_removesOldUnconfirmedCustomers_andKeepsEveryOtherAccount() {
    Instant old = Instant.now().minus(Duration.ofDays(8));
    User stale = saveUnverifiedCustomer(TestData.email(), old);
    asTenant(() ->
        resetTokens.save(
            new PasswordResetToken(
                stale.getId(), TestData.hex(64), Instant.now().plusSeconds(60))));
    final User recent = saveUnverifiedCustomer(TestData.email(), Instant.now());
    User confirmed = saveUnverifiedCustomer(TestData.email(), old);
    jdbc.sql("update users set email_verified_at = now() where id = ?")
        .param(confirmed.getId())
        .update();
    User invited = saveUnverifiedCustomer(TestData.email(), old);
    jdbc.sql("update users set invited_at = now() where id = ?").param(invited.getId()).update();
    User staff = saveUnverifiedCustomer(TestData.email(), old);
    asTenant(() -> {
      User loaded = users.findWithRolesById(staff.getId()).orElseThrow();
      loaded.grant(Role.STAFF);
      return users.saveAndFlush(loaded);
    });

    int removed =
        unverifiedAccounts.deleteUnverifiedCustomersCreatedBefore(
            Instant.now().minus(Duration.ofDays(7)));

    assertThat(removed).isPositive();
    assertThat(
            jdbc.sql("select id from users where tenant_id = ?")
                .param(tenantId)
                .query(UUID.class)
                .list())
        .containsExactlyInAnyOrder(
            recent.getId(), confirmed.getId(), invited.getId(), staff.getId());
  }

  private User saveVerifiedCustomer() {
    return asTenant(() -> {
      User user = new User(email, passwordEncoder.encode(password), "Ana", Role.CUSTOMER);
      user.markEmailVerified(Instant.now());
      return users.saveAndFlush(user);
    });
  }

  private User saveUnverifiedCustomer(String address, Instant createdAt) {
    User user =
        asTenant(() ->
            users.saveAndFlush(
                new User(address, passwordEncoder.encode(password), "Ana", Role.CUSTOMER)));
    jdbc.sql("update users set created_at = ? where id = ?")
        .params(OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC), user.getId())
        .update();
    return user;
  }

  private User userByEmail() {
    return asTenant(() -> users.findByEmail(email).orElseThrow());
  }

  private List<String> auditActions(UUID userId) {
    return jdbc.sql("select action from audit_events where target_id = ? order by created_at, id")
        .param(userId.toString())
        .query(String.class)
        .list();
  }

  private ResultActions register(String address, String chosenPassword) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/register")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(
                    Map.of("email", address, "password", chosenPassword, "name", "Ana"))));
  }

  private ResultActions verify(String token) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/email/verify")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token))));
  }

  private ResultActions resend(String accessToken) throws Exception {
    return mvc.perform(
        post("/api/v1/me/email/verification")
            .header("X-Tenant", slug)
            .header("Authorization", "Bearer %s".formatted(accessToken)));
  }

  private ResultActions changeEmail(String accessToken, String newEmail) throws Exception {
    return mvc.perform(
        post("/api/v1/me/email")
            .header("X-Tenant", slug)
            .header("Authorization", "Bearer %s".formatted(accessToken))
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(
                    Map.of("newEmail", newEmail, "currentPassword", password))));
  }

  private ResultActions confirmEmailChange(String token) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/email/confirm")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token))));
  }

  private ResultActions addresses(String accessToken) throws Exception {
    return mvc.perform(
        get("/api/v1/me/addresses")
            .header("X-Tenant", slug)
            .header("Authorization", "Bearer %s".formatted(accessToken)));
  }

  private ResultActions forgot(String address) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/password/forgot")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", address))));
  }

  private ResultActions reset(String token, String newPassword) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/password/reset")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token, "password", newPassword))));
  }

  private ResultActions login(String address, String chosenPassword) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(Map.of("email", address, "password", chosenPassword))));
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/refresh").header("X-Tenant", slug).cookie(cookie).with(csrf()));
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

  private static MimeMessage awaitMail(String subject, String recipient) {
    return new Mailbox(SMTP).await(subject, recipient);
  }

  private static void awaitMailCount(int count) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> SMTP.getReceivedMessages().length >= count);
  }

  private static String sha256(String value) throws NoSuchAlgorithmException {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
  }

  private static String to(MimeMessage message) {
    try {
      return ((InternetAddress) message.getAllRecipients()[0]).getAddress();
    } catch (MessagingException e) {
      throw new IllegalStateException(e);
    }
  }
}

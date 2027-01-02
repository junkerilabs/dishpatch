package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.PlatformAuditEntry;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.PlatformAuditEntryRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.OperatorSignInFlow;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * An administrator invites an operator, who chooses a password with the link the real email task
 * sends (KAN-321).
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class OperatorInvitationIT {

  private static final String OPERATORS = OperatorController.PATH;
  private static final String ACCEPT = OperatorSignInController.AUTH_PATH + "/invitation";
  private static final String SUBJECT = "You were added as a platform operator";
  private static final Pattern LINK_TOKEN =
      Pattern.compile("http://localhost:3000/accept-invite\\?token=([A-Za-z0-9_-]+)");

  @RegisterExtension
  static final GreenMailExtension SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private OperatorRepository operators;
  @Autowired private PlatformAuditEntryRepository audit;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private Clock clock;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private final Mailbox mailbox = new Mailbox(SMTP);
  private final String email = TestData.email();
  private final String password = TestData.password();
  private Operator admin;

  @DynamicPropertySource
  static void smtp(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "127.0.0.1");
    registry.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
  }

  @BeforeEach
  void createAdministrator() throws Exception {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
    SMTP.purgeEmailFromAllMailboxes();
    admin = operator(OperatorRole.ADMIN);
  }

  @AfterEach
  void removeOperators() {
    schemaOwner.jdbc().sql("delete from platform_operators").update();
  }

  @Test
  void invited_choosesPasswordSignsInAndSetsUpAnAuthenticator() throws Exception {
    String name = TestData.fullName();

    invite(admin, Duration.ZERO, email.toUpperCase(Locale.ROOT), name, "BILLING")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.email").value(email))
        .andExpect(jsonPath("$.name").value(name))
        .andExpect(jsonPath("$.role").value("BILLING"))
        .andExpect(jsonPath("$.invitedAt").exists())
        .andExpect(jsonPath("$.authenticatorSetUp").value(false))
        .andExpect(jsonPath("$.password").doesNotExist())
        .andExpect(header().string("Location", "%s/%s".formatted(OPERATORS, invited().getId())));
    String mail = Mailbox.text(mailbox.await(SUBJECT, email));
    assertThat(mail).contains("expires in 24 hours");
    String token = Mailbox.find(LINK_TOKEN, mail);
    assertThat(storedTokenHash()).hasSize(64).isNotEqualTo(token);

    accept(token, password).andExpect(status().isNoContent());

    assertThat(invited().getInvitedAt()).isEmpty();
    new OperatorSignInFlow(mvc, json).signInFirstTime(email, password);
    UUID id = invited().getId();
    assertThat(actorOf("OPERATOR_CREATED", id)).isEqualTo(admin.getId());
    assertThat(actorOf("OPERATOR_INVITATION_ACCEPTED", id)).isEqualTo(id);
    // Every administrator hears about a new operator (KAN-242).
    mailbox.await("Platform operator security alert", admin.getEmail(), "was added as a platform");
  }

  @Test
  void link_worksOnce() throws Exception {
    inviteSupport();
    String token = emailedToken();
    accept(token, password).andExpect(status().isNoContent());

    acceptIsRefused(token);
    assertThat(passwordEncoder.matches(password, invited().getPasswordHash())).isTrue();
  }

  @Test
  void link_thatRanOut_isRefusedUntilOneIsResent() throws Exception {
    inviteSupport();
    String old = emailedToken();
    schemaOwner
        .jdbc()
        .sql("update platform_operators set invitation_expires_at = :at where email = :email")
        .param("at", clock.instant().minusSeconds(1).atOffset(ZoneOffset.UTC))
        .param("email", email)
        .update();
    acceptIsRefused(old);

    SMTP.purgeEmailFromAllMailboxes();
    resend(invited().getId(), Duration.ZERO).andExpect(status().isNoContent());
    String fresh = emailedToken();

    assertThat(fresh).isNotEqualTo(old);
    acceptIsRefused(old);
    accept(fresh, password).andExpect(status().isNoContent());
    assertThat(actorOf("OPERATOR_INVITATION_RESENT", invited().getId())).isEqualTo(admin.getId());
  }

  /** A leaked link ends with the resend itself, not with the email that follows it. */
  @Test
  void resend_endsTheOldLinkAtOnce() throws Exception {
    inviteSupport();
    String leaked = emailedToken();

    resend(invited().getId(), Duration.ZERO).andExpect(status().isNoContent());

    acceptIsRefused(leaked);
  }

  @Test
  void weakPassword_isRefusedAndLeavesTheLinkUsable() throws Exception {
    inviteSupport();
    String token = emailedToken();

    accept(token, "short")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PASSWORD_TOO_SHORT"));
    accept(token, password).andExpect(status().isNoContent());
  }

  @Test
  void disabledOperator_cannotUseTheirLink() throws Exception {
    inviteSupport();
    String token = emailedToken();
    act(post("%s/{id}/disable".formatted(OPERATORS), invited().getId()), admin, Duration.ZERO)
        .andExpect(status().isNoContent());

    acceptIsRefused(token);
    resend(invited().getId(), Duration.ZERO)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
  }

  @Test
  void resend_afterPasswordWasChosen_isRefused() throws Exception {
    resend(admin.getId(), Duration.ZERO)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
    resend(UUID.randomUUID(), Duration.ZERO).andExpect(status().isNotFound());
  }

  @Test
  void signInReset_emailsLink_andOldPasswordAndSessionEnd_whileAuthenticatorStays()
      throws Exception {
    Operator colleague = signedInColleague();

    resetSignIn(colleague.getId(), false).andExpect(status().isNoContent());

    String chosen = TestData.password();
    signIn(colleague, password).andExpect(status().isUnauthorized());
    accept(resetToken(colleague), chosen).andExpect(status().isNoContent());
    signIn(colleague, chosen)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nextStep").value("ENTER_CODE"));
    assertThat(actorOf("OPERATOR_PASSWORD_RESET", colleague.getId())).isEqualTo(admin.getId());
  }

  /** The password the operator had cannot set up the new authenticator: only the link's can. */
  @Test
  void signInReset_ofAuthenticatorToo_leavesNothingTheOldPasswordOpens() throws Exception {
    Operator colleague = signedInColleague();

    resetSignIn(colleague.getId(), true).andExpect(status().isNoContent());

    signIn(colleague, password).andExpect(status().isUnauthorized());
    String chosen = TestData.password();
    accept(resetToken(colleague), chosen).andExpect(status().isNoContent());
    new OperatorSignInFlow(mvc, json).signInFirstTime(colleague.getEmail(), chosen);
    assertThat(actorOf("OPERATOR_TOTP_RESET", colleague.getId())).isEqualTo(admin.getId());
  }

  @Test
  void signInReset_ofOwnAccountOrDisabledOperator_isRefused() throws Exception {
    Operator disabled = operator(OperatorRole.SUPPORT);
    disabled.disable();
    operators.saveAndFlush(disabled);

    resetSignIn(admin.getId(), false)
        .andExpect(jsonPath("$.code").value("OPERATOR_SELF_ACTION_NOT_ALLOWED"));
    resetSignIn(disabled.getId(), false)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
    resetSignIn(UUID.randomUUID(), false).andExpect(status().isNotFound());
  }

  @Test
  void invite_withTakenEmail_isRefused() throws Exception {
    invite(admin, Duration.ZERO, admin.getEmail(), TestData.fullName(), "SUPPORT")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"));
  }

  @Test
  void invite_needsAdministratorWithFreshCode() throws Exception {
    Operator support = operator(OperatorRole.SUPPORT);

    invite(admin, Duration.ofMinutes(6), email, TestData.fullName(), "ADMIN")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
    invite(support, Duration.ZERO, email, TestData.fullName(), "ADMIN")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

    assertThat(operators.findByEmail(email)).isEmpty();
  }

  @Test
  void invite_byAdministratorLockedMeanwhile_isRefused() throws Exception {
    schemaOwner
        .jdbc()
        .sql("update platform_operators set locked_until = :until where id = :id")
        .param("until", clock.instant().plus(Duration.ofHours(1)).atOffset(ZoneOffset.UTC))
        .param("id", admin.getId())
        .update();

    invite(admin, Duration.ZERO, email, TestData.fullName(), "ADMIN")
        .andExpect(status().isUnauthorized());
    assertThat(operators.findByEmail(email)).isEmpty();
  }

  private Operator signedInColleague() throws Exception {
    Operator colleague = operator(OperatorRole.SUPPORT);
    new OperatorSignInFlow(mvc, json).signInFirstTime(colleague.getEmail(), password);
    return colleague;
  }

  private ResultActions resetSignIn(UUID operatorId, boolean authenticatorToo) throws Exception {
    return act(
        post("%s/{id}/sign-in-reset".formatted(OPERATORS), operatorId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("authenticatorToo", authenticatorToo))),
        admin,
        Duration.ZERO);
  }

  private ResultActions signIn(Operator operator, String with) throws Exception {
    return new OperatorSignInFlow(mvc, json).login(operator.getEmail(), with);
  }

  private String resetToken(Operator operator) {
    return Mailbox.find(
        LINK_TOKEN, Mailbox.text(mailbox.await("Choose a new password", operator.getEmail())));
  }

  private void inviteSupport() throws Exception {
    invite(admin, Duration.ZERO, email, TestData.fullName(), "SUPPORT")
        .andExpect(status().isCreated());
  }

  private ResultActions invite(
      Operator caller, Duration sinceCode, String to, String name, String role) throws Exception {
    return act(
        post(OPERATORS)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", to, "name", name, "role", role))),
        caller,
        sinceCode);
  }

  private ResultActions resend(UUID operatorId, Duration sinceCode) throws Exception {
    return act(post("%s/{id}/invitation".formatted(OPERATORS), operatorId), admin, sinceCode);
  }

  private ResultActions act(
      MockHttpServletRequestBuilder request, Operator caller, Duration sinceCode) throws Exception {
    String token =
        tokens
            .issueForOperator(
                caller.getId(), caller.getRole().tokenRoles(), clock.instant().minus(sinceCode))
            .value();
    return mvc.perform(request.with(csrf()).header("Authorization", "Bearer %s".formatted(token)));
  }

  private ResultActions accept(String token, String chosen) throws Exception {
    return mvc.perform(
        post(ACCEPT)
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token, "password", chosen))));
  }

  private void acceptIsRefused(String token) throws Exception {
    accept(token, TestData.password())
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_RESET_TOKEN"));
  }

  private String emailedToken() {
    return Mailbox.find(LINK_TOKEN, Mailbox.text(mailbox.await(SUBJECT, email)));
  }

  private String storedTokenHash() {
    return schemaOwner
        .jdbc()
        .sql("select invitation_token_hash from platform_operators where email = :email")
        .param("email", email)
        .query(String.class)
        .single();
  }

  private Operator invited() {
    return operators.findByEmail(email).orElseThrow();
  }

  private UUID actorOf(String action, UUID operatorId) {
    return audit.findByTargetId(operatorId.toString(), Pageable.ofSize(20)).stream()
        .filter(entry -> action.equals(entry.getAction()))
        .findFirst()
        .flatMap(PlatformAuditEntry::getActorId)
        .orElseThrow();
  }

  private Operator operator(OperatorRole role) {
    return operators.saveAndFlush(
        new Operator(
            TestData.email(), passwordEncoder.encode(password), TestData.fullName(), role));
  }
}

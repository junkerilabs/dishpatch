package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An owner sets up the restaurant's own mail account and removes it again, with two live SMTP
 * servers: the platform's and the restaurant's, which needs a sign-in (KAN-61). Where an email
 * arrives shows whose account sent it.
 */
@TestPropertySource(properties = "dishpatch.mail.allow-unsafe-tenant-servers=true")
class OwnMailAccountE2eIT extends ApiE2eTest {

  private static final String ACCOUNT = "/api/v1/admin/mail-account";
  private static final String TEST_EMAILS = ACCOUNT + "/test-emails";
  private static final String TEST_SUBJECT = "Your mail account works";
  private static final String RESET_SUBJECT = "Reset your password";
  private static final String USERNAME = "pasta-smtp";
  private static final String SMTP_PASSWORD = TestData.password();
  private static final String SENDER = TestData.email();

  @RegisterExtension
  static final GreenMailExtension OWN =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(
              GreenMailConfiguration.aConfig().withUser(SENDER, USERNAME, SMTP_PASSWORD))
          .withPerMethodLifecycle(false);

  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private String ownerEmail;
  private ApiSession owner;

  @BeforeEach
  void setUp() {
    tenant = newTenant();
    ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
  }

  @Test
  void owner_movesGuestsEmailsToTheirOwnAccount_changesIt_andGoesBack() throws Exception {
    String guest = newEmail();
    saveUser(tenant, guest, Role.CUSTOMER);
    expectAccount(owner.get(ACCOUNT), "\"0\"", false);
    MimeMessage before = resetFor(guest, mailbox());
    assertThat(sender(before).getAddress()).startsWith("no-reply@");
    assertThat(sender(before).getPersonal()).isEqualTo(tenant.getName());

    // An account that cannot sign in is never saved.
    refused(use("\"0\"", request(TestData.password())), "MAIL_SIGN_IN_REFUSED");
    expectAccount(owner.get(ACCOUNT), "\"0\"", false);

    expectAccount(use("\"0\"", request(SMTP_PASSWORD)), "\"1\"", true);
    MimeMessage after = resetFor(guest, new Mailbox(OWN));
    assertThat(sender(after).getAddress()).isEqualTo(SENDER);
    assertThat(sender(after).getPersonal()).isEqualTo("Pasta Place");
    assertThat(Mailbox.html(after)).contains("Sent by Pasta Place");

    // The saved password goes with the same server and account.
    Map<String, Object> renamed = request(null);
    renamed.put("fromName", "Pasta Palace");
    expectAccount(use("\"1\"", renamed), "\"2\"", true);
    owner.post(TEST_EMAILS, null).expectStatus().isNoContent();
    MimeMessage test = new Mailbox(OWN).await(TEST_SUBJECT, ownerEmail);
    assertThat(sender(test).getPersonal()).isEqualTo("Pasta Palace");

    owner.send(HttpMethod.DELETE, ACCOUNT, null, headers -> {}).expectStatus().isNoContent();
    expectAccount(owner.get(ACCOUNT), "\"0\"", false);
    owner.post(TEST_EMAILS, null).expectStatus().isNotFound();
    assertThat(new Mailbox(OWN).count(RESET_SUBJECT, guest)).isEqualTo(1);
    assertThat(auditedActions())
        .containsExactly("MAIL_SETTINGS_SAVED", "MAIL_SETTINGS_SAVED", "MAIL_SETTINGS_REMOVED");
  }

  @Test
  void theTeamsEmails_keepComingFromThePlatform() throws Exception {
    expectAccount(use("\"0\"", request(SMTP_PASSWORD)), "\"1\"", true);

    MimeMessage reset = resetFor(ownerEmail, mailbox());

    assertThat(sender(reset).getPersonal()).isEqualTo("Coneeko");
    assertThat(new Mailbox(OWN).count(RESET_SUBJECT, ownerEmail)).isZero();
  }

  @Test
  void requestsThatCannotWork_areRefused() {
    Map<String, Object> request = request(SMTP_PASSWORD);

    use("\"7\"", request).expectStatus().isEqualTo(412);
    owner.send(HttpMethod.PUT, ACCOUNT, request, headers -> {}).expectStatus().isEqualTo(428);
    refused(use("\"0\"", request(null)), "MAIL_PASSWORD_REQUIRED");
    Map<String, Object> badAddress = request(SMTP_PASSWORD);
    badAddress.put("fromAddress", "orders");
    use("\"0\"", badAddress).expectStatus().isBadRequest();
    owner.post(TEST_EMAILS, null).expectStatus().isNotFound();
    expectAccount(owner.get(ACCOUNT), "\"0\"", false);
  }

  /** Asks for a password reset and waits for its email in the mailbox it should reach. */
  private MimeMessage resetFor(String email, Mailbox expected) {
    browser(tenant)
        .post("/api/v1/auth/password/forgot", Map.of("email", email))
        .expectStatus()
        .isAccepted();
    return expected.await(RESET_SUBJECT, email);
  }

  private static InternetAddress sender(MimeMessage message) throws Exception {
    return (InternetAddress) message.getFrom()[0];
  }

  private ResponseSpec use(String version, Map<String, Object> request) {
    return owner.send(
        HttpMethod.PUT, ACCOUNT, request, headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static Map<String, Object> request(String password) {
    Map<String, Object> request = new HashMap<>();
    request.put("host", "127.0.0.1");
    request.put("port", OWN.getSmtp().getPort());
    request.put("tlsMode", "NONE");
    request.put("username", USERNAME);
    if (password != null) {
      request.put("password", password);
    }
    request.put("fromAddress", SENDER);
    request.put("fromName", "Pasta Place");
    return request;
  }

  private static void refused(ResponseSpec response, String code) {
    response.expectStatus().isEqualTo(422).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private static void expectAccount(ResponseSpec response, String version, boolean own) {
    response
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, version)
        .expectBody()
        .jsonPath("$.ownAccount")
        .isEqualTo(own)
        .jsonPath("$.password")
        .doesNotExist();
  }

  private List<String> auditedActions() {
    return JdbcClient.create(dataSource)
        .sql(
            "select action from audit_events where tenant_id = ? and action like 'MAIL_SETTINGS%'"
                + " order by created_at")
        .param(tenant.getId())
        .query(String.class)
        .list();
  }
}

package dev.manish.dishpatch.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.mock.env.MockEnvironment;

/** Under the prod profile, mail settings that would send unencrypted stop startup (KAN-270). */
class MailConfigurationTest {

  private final MailConfiguration configuration = new MailConfiguration();

  @Test
  void prod_requiredStarttls_starts() {
    assertThat(configuration.smtpSenders(starttls("smtp.example.com", "true"), safe(), prod()))
        .isNotNull();
  }

  @Test
  void prod_implicitTls_starts() {
    MailProperties mail = starttls("smtp.example.com", "false");
    mail.getSsl().setEnabled(true);

    assertThat(configuration.smtpSenders(mail, safe(), prod())).isNotNull();
  }

  @Test
  void prod_starttlsSwitchedOff_failsToStart() {
    assertThatIllegalStateException()
        .isThrownBy(
            () -> configuration.smtpSenders(starttls("smtp.example.com", "false"), safe(), prod()))
        .withMessageContaining("MAIL_STARTTLS");
  }

  @Test
  void prod_unsafeTenantServersAllowed_failsToStart() {
    MailSettings unsafe = new MailSettings("orders@example.com", "Dishpatch", true);

    assertThatIllegalStateException()
        .isThrownBy(
            () -> configuration.smtpSenders(starttls("smtp.example.com", "true"), unsafe, prod()))
        .withMessageContaining("allow-unsafe-tenant-servers");
  }

  @Test
  void prod_starttlsEnabledButNotRequired_failsToStart() {
    MailProperties mail = starttls("smtp.example.com", "true");
    mail.getProperties().put("mail.smtp.starttls.required", "false");

    assertThatIllegalStateException()
        .isThrownBy(() -> configuration.smtpSenders(mail, safe(), prod()));
  }

  @Test
  void prod_starttlsRequiredButNotEnabled_failsToStart() {
    MailProperties mail = starttls("smtp.example.com", "true");
    mail.getProperties().put("mail.smtp.starttls.enable", "false");

    assertThatIllegalStateException()
        .isThrownBy(() -> configuration.smtpSenders(mail, safe(), prod()));
  }

  @Test
  void prod_stagingMailpitWithoutLogin_starts() {
    assertThat(
            configuration.smtpSenders(
                starttls(MailConfiguration.STAGING_MAILPIT_HOST, "false"), safe(), staging()))
        .isNotNull();
  }

  @Test
  void prod_mailpitNameOutsideStaging_failsToStart() {
    MockEnvironment production = prod();
    production.setProperty(MailConfiguration.DEPLOY_ENVIRONMENT_PROPERTY, "production");

    assertThatIllegalStateException()
        .isThrownBy(() ->
            configuration.smtpSenders(
                starttls(MailConfiguration.STAGING_MAILPIT_HOST, "false"), safe(), production));
    assertThatIllegalStateException()
        .isThrownBy(() ->
            configuration.smtpSenders(
                starttls(MailConfiguration.STAGING_MAILPIT_HOST, "false"), safe(), prod()));
  }

  @Test
  void prod_mailpitNameWithLogin_failsToStart() {
    MailProperties mail = starttls(MailConfiguration.STAGING_MAILPIT_HOST, "false");
    mail.setUsername("relay");
    mail.setPassword(TestData.password());

    assertThatIllegalStateException()
        .isThrownBy(() -> configuration.smtpSenders(mail, safe(), staging()));
  }

  @Test
  void otherProfiles_plainMail_starts() {
    assertThat(
            configuration.smtpSenders(
                starttls("localhost", "false"),
                new MailSettings("orders@example.com", "Dishpatch", true),
                new MockEnvironment()))
        .isNotNull();
  }

  private static MailProperties starttls(String host, String required) {
    MailProperties mail = new MailProperties();
    mail.setHost(host);
    mail.getProperties().put("mail.smtp.starttls.enable", required);
    mail.getProperties().put("mail.smtp.starttls.required", required);
    return mail;
  }

  private static MailSettings safe() {
    return new MailSettings("orders@example.com", "Dishpatch", false);
  }

  private static MockEnvironment prod() {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("prod");
    return environment;
  }

  private static MockEnvironment staging() {
    MockEnvironment environment = prod();
    environment.setProperty(MailConfiguration.DEPLOY_ENVIRONMENT_PROPERTY, "staging");
    return environment;
  }
}

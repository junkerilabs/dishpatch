package dev.manish.dishpatch.notification.infrastructure;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.templateresolver.ITemplateResolver;

/**
 * Mail beans beyond Spring Boot's: the system account's {@code JavaMailSender} and the Thymeleaf
 * engine come from Boot's auto-configuration.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MailSettings.class)
public class MailConfiguration {

  private static final String STARTTLS_ENABLE = "mail.smtp.starttls.enable";
  private static final String STARTTLS_REQUIRED = "mail.smtp.starttls.required";

  /** Set in each deploy's .env (deploy/compose.yaml); only staging's may use Mailpit. */
  static final String DEPLOY_ENVIRONMENT_PROPERTY = "DEPLOY_ENVIRONMENT";

  /** The Compose service name of staging's mail catcher, the one server allowed without TLS. */
  static final String STAGING_MAILPIT_HOST = "mailpit";

  /**
   * Builds restaurants' SMTP clients with the system account's timeouts. Stops startup when the
   * system SMTP host is not set, which can only happen under the {@code prod} profile.
   *
   * <p>Under the {@code prod} profile it also refuses settings that would send mail unencrypted
   * (KAN-270), whatever overrides the defaults: the system account needs TLS from the first byte or
   * enabled and required STARTTLS, unless it is staging's Mailpit container with no login on a
   * deploy whose {@code DEPLOY_ENVIRONMENT} is {@code staging}, and restaurants' accounts may not
   * be allowed onto unsafe servers.
   *
   * @param mail Spring Boot's {@code spring.mail.*} settings
   * @param settings the platform mail settings
   * @param environment the active profiles
   * @return the factory
   */
  @Bean
  SmtpSenders smtpSenders(MailProperties mail, MailSettings settings, Environment environment) {
    Assert.hasText(mail.getHost(), "spring.mail.host (MAIL_HOST) must be set");
    if (environment.matchesProfiles("prod")) {
      // Jakarta Mail starts STARTTLS only when it is enabled; required alone sends nothing safely.
      boolean encrypted =
          mail.getSsl().isEnabled()
              || ("true".equalsIgnoreCase(mail.getProperties().get(STARTTLS_ENABLE))
                  && "true".equalsIgnoreCase(mail.getProperties().get(STARTTLS_REQUIRED)));
      // Staging runs the prod profile and sends all mail to the Mailpit container beside the app
      // (deploy/compose.yaml), over the host's own Docker network and with no login to protect.
      // Only a deploy whose environment is staging may, so a copied MAIL_HOST can't turn it on in
      // production.
      boolean stagingMailpit =
          "staging".equals(environment.getProperty(DEPLOY_ENVIRONMENT_PROPERTY))
              && STAGING_MAILPIT_HOST.equals(mail.getHost())
              && !StringUtils.hasText(mail.getUsername())
              && !StringUtils.hasText(mail.getPassword());
      Assert.state(
          encrypted || stagingMailpit,
          "Under the prod profile mail needs MAIL_IMPLICIT_TLS=true or MAIL_STARTTLS=true");
      Assert.state(
          !settings.allowUnsafeTenantServers(),
          "dishpatch.mail.allow-unsafe-tenant-servers must stay false under the prod profile");
    }
    return new SmtpSenders(mail.getProperties(), settings.allowUnsafeTenantServers());
  }

  /**
   * Resolves the plain-text part of an email, {@code templates/mail/<name>.txt}, in Thymeleaf's
   * text mode. Boot's own resolver serves the HTML part from {@code templates/mail/<name>.html}.
   *
   * @return the resolver, asked before Boot's
   */
  @Bean
  ITemplateResolver textMailTemplateResolver() {
    ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
    resolver.setPrefix("templates/");
    resolver.setResolvablePatterns(Set.of("mail/*.txt"));
    resolver.setTemplateMode(TemplateMode.TEXT);
    resolver.setCharacterEncoding(StandardCharsets.UTF_8.name());
    resolver.setCheckExistence(true);
    resolver.setOrder(0);
    return resolver;
  }
}

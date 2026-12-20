package dev.manish.dishpatch.notification.infrastructure;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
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

  /**
   * Builds restaurants' SMTP clients with the system account's timeouts. Stops startup when the
   * system SMTP host is not set, which can only happen under the {@code prod} profile.
   *
   * @param mail Spring Boot's {@code spring.mail.*} settings
   * @param settings the platform mail settings
   * @return the factory
   */
  @Bean
  SmtpSenders smtpSenders(MailProperties mail, MailSettings settings) {
    Assert.hasText(mail.getHost(), "spring.mail.host (MAIL_HOST) must be set");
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

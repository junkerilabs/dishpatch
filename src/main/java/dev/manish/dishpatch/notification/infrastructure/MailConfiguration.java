package dev.manish.dishpatch.notification.infrastructure;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.mail.autoconfigure.MailProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.security.crypto.encrypt.TextEncryptor;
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
   * Encrypts restaurants' SMTP passwords at rest with Spring Security's AES-256-GCM encryptor: a
   * random IV per value, the key derived from the configured secret and salt with
   * PBKDF2-HMAC-SHA256, the result hex encoded.
   *
   * @param settings the secret and salt
   * @return the encryptor
   */
  @Bean
  TextEncryptor mailPasswordEncryptor(MailSettings settings) {
    return new HexTextEncryptor(
        AesGcmBytesEncryptor.withPassword(
                settings.settingsEncryptionKey(), settings.settingsEncryptionSalt())
            .build());
  }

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

  /**
   * Text over a bytes encryptor: UTF-8 in, hex out. Spring Security's own hex wrapper is package
   * private, and its public factory for it ({@code Encryptors.delux}) is deprecated.
   *
   * @param bytes the encryptor
   */
  record HexTextEncryptor(BytesEncryptor bytes) implements TextEncryptor {

    @Override
    public String encrypt(String text) {
      return HexFormat.of().formatHex(bytes.encrypt(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public String decrypt(String encryptedText) {
      return new String(
          bytes.decrypt(HexFormat.of().parseHex(encryptedText)), StandardCharsets.UTF_8);
    }
  }
}

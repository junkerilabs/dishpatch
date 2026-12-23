package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.infrastructure.MailSettings;
import dev.manish.dishpatch.notification.infrastructure.SmtpSenders;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import jakarta.validation.Valid;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

/**
 * Renders and sends one email through the right SMTP account.
 *
 * <p>With a tenant bound and that tenant's own account set, the message goes through that account
 * with its sender address and name. Otherwise it goes through the system account ({@code
 * spring.mail.*}) as {@link MailSettings#fromAddress()}. The sender name is the brand name the
 * templates show as {@code brandName}.
 *
 * <p>Sending is synchronous and throws on failure, so it belongs inside a side-effect task ({@code
 * SideEffectRetries.retryThenKeep()}), which retries it. The task carries ids, not addresses: its
 * handler loads the recipient and builds the {@link MailMessage} when it runs.
 */
@Service
@Validated
public class Mailer {

  private static final Logger LOG = LoggerFactory.getLogger(Mailer.class);

  private final JavaMailSender systemSender;
  private final SmtpSenders smtpSenders;
  private final TenantMailSettingsService settingsService;
  private final MailSettings settings;
  private final ITemplateEngine templates;

  /**
   * Creates the mailer.
   *
   * @param systemSender the system account, from Spring Boot's mail auto-configuration
   * @param smtpSenders builds clients for restaurants' own accounts
   * @param settingsService reads the current restaurant's account
   * @param settings the system sender address and name
   * @param templates the Thymeleaf engine
   */
  public Mailer(
      JavaMailSender systemSender,
      SmtpSenders smtpSenders,
      TenantMailSettingsService settingsService,
      MailSettings settings,
      ITemplateEngine templates) {
    this.systemSender = systemSender;
    this.smtpSenders = smtpSenders;
    this.settingsService = settingsService;
    this.settings = settings;
    this.templates = templates;
  }

  /**
   * Renders the message's HTML and plain-text parts and sends it.
   *
   * @param message the message
   * @throws org.springframework.mail.MailException when it cannot be built or sent
   */
  public void send(@Valid MailMessage message) {
    Optional<SmtpAccount> account =
        TenantContext.current().isPresent() ? settingsService.currentAccount() : Optional.empty();
    JavaMailSender sender = account.map(smtpSenders::forAccount).orElse(systemSender);
    String fromAddress = account.map(SmtpAccount::fromAddress).orElse(settings.fromAddress());
    String fromName = account.map(SmtpAccount::fromName).orElse(settings.fromName());

    Context context = new Context(Locale.ROOT, message.variables());
    context.setVariable("brandName", fromName);
    String html = templates.process("mail/" + message.template(), context);
    String text = templates.process("mail/" + message.template() + ".txt", context);

    MimeMessage mime = sender.createMimeMessage();
    try {
      MimeMessageHelper helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
      helper.setFrom(fromAddress, fromName);
      helper.setTo(message.to());
      helper.setSubject(message.subject());
      if (message.replyTo() != null) {
        helper.setReplyTo(message.replyTo());
      }
      helper.setText(text, html);
    } catch (MessagingException | UnsupportedEncodingException e) {
      throw new MailPreparationException("Could not build the email", e);
    }
    sender.send(mime);
    LOG.atInfo()
        .setMessage("Email sent")
        .addKeyValue("template", message.template())
        .addKeyValue("account", account.isPresent() ? "tenant" : "system")
        .log();
  }
}

package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.infrastructure.MailSettings;
import dev.manish.dishpatch.notification.infrastructure.SmtpSenders;
import dev.manish.dishpatch.platform.RestaurantNames;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import jakarta.validation.Valid;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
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
 * <p>A message to a guest comes from the bound restaurant: through its own account once it has one,
 * with that account's sender address and name, and until then through the system account ({@code
 * spring.mail.*}) with the restaurant's name. A message to a restaurant's team or an operator
 * always comes from the platform, so that it still arrives when the restaurant's account is broken.
 * The sender name is the brand name the templates show as {@code brandName}, and a message to a
 * guest looks like the restaurant's website ({@link EmailLooks}), which the templates read as
 * {@code look}.
 *
 * <p>Sending is synchronous and throws on failure, so it belongs inside a side-effect task ({@code
 * SideEffectRetries.retryThenKeep()}), which retries it. The task carries ids, not addresses: its
 * handler loads the recipient and builds the {@link MailMessage} when it runs.
 */
@Service
@Validated
public class Mailer {

  private static final Logger LOG = LoggerFactory.getLogger(Mailer.class);

  /** The platform's icon, beside its name on its own emails. The layout names it. */
  private static final String PLATFORM_ICON = "platform-icon";

  private static final ClassPathResource PLATFORM_ICON_FILE =
      new ClassPathResource("mail/heyord-icon.png");

  private final JavaMailSender systemSender;
  private final SmtpSenders smtpSenders;
  private final TenantMailSettingsService settingsService;
  private final MailSettings settings;
  private final RestaurantNames restaurants;
  private final EmailLooks looks;
  private final ITemplateEngine templates;

  /**
   * Creates the mailer.
   *
   * @param systemSender the system account, from Spring Boot's mail auto-configuration
   * @param smtpSenders builds clients for restaurants' own accounts
   * @param settingsService reads the current restaurant's account
   * @param settings the system sender address and name
   * @param restaurants names the bound restaurant
   * @param looks how the restaurant's and the platform's emails look
   * @param templates the Thymeleaf engine
   */
  public Mailer(
      JavaMailSender systemSender,
      SmtpSenders smtpSenders,
      TenantMailSettingsService settingsService,
      MailSettings settings,
      RestaurantNames restaurants,
      EmailLooks looks,
      ITemplateEngine templates) {
    this.systemSender = systemSender;
    this.smtpSenders = smtpSenders;
    this.settingsService = settingsService;
    this.settings = settings;
    this.restaurants = restaurants;
    this.looks = looks;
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
        message.guest() ? settingsService.currentAccount() : Optional.empty();
    JavaMailSender sender =
        account.<JavaMailSender>map(smtpSenders::forAccount).orElse(systemSender);
    String fromAddress = account.map(SmtpAccount::fromAddress).orElse(settings.fromAddress());
    Rendered rendered = render(message, account);

    MimeMessage mime = sender.createMimeMessage();
    try {
      MimeMessageHelper helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
      helper.setFrom(fromAddress, rendered.from());
      helper.setTo(message.to());
      helper.setSubject(message.subject());
      if (message.replyTo() != null) {
        helper.setReplyTo(message.replyTo());
      }
      helper.setText(rendered.text(), rendered.html());
      if (message.stopLink() != null) {
        // What Gmail and Yahoo ask of offers, for the "Unsubscribe" beside the sender's name.
        mime.setHeader("List-Unsubscribe", "<%s>".formatted(message.stopLink()));
        mime.setHeader("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
      }
      if (!message.guest()) {
        // In the email itself, so it shows without loading anything.
        helper.addInline(PLATFORM_ICON, PLATFORM_ICON_FILE);
      }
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

  /**
   * A message as it would be sent, for somebody to look at.
   *
   * @param message the message
   * @return its sender's name and both parts
   */
  public Rendered render(@Valid MailMessage message) {
    return render(message, message.guest() ? settingsService.currentAccount() : Optional.empty());
  }

  private Rendered render(MailMessage message, Optional<SmtpAccount> account) {
    String fromName =
        account.map(SmtpAccount::fromName).orElseGet(() -> systemName(message.guest()));
    Context context = new Context(Locale.ROOT, message.variables());
    context.setVariable("brandName", fromName);
    context.setVariable("look", message.guest() ? looks.ofRestaurant() : looks.ofPlatform());
    return new Rendered(
        fromName,
        templates.process("mail/" + message.template(), context),
        templates.process("mail/" + message.template() + ".txt", context));
  }

  /**
   * A message's content.
   *
   * @param from the sender's name
   * @param html the HTML part
   * @param text the plain-text part
   */
  public record Rendered(String from, String html, String text) {}

  /** The sender name on the system account. */
  private String systemName(boolean guest) {
    return guest ? restaurants.currentName() : settings.fromName();
  }
}

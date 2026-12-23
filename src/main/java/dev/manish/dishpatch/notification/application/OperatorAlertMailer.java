package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OperatorAlertMail;
import dev.manish.dishpatch.identity.OperatorSecurityAlertMail;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Sends identity's operator security alerts with the {@code operator-security-alert} template,
 * through the platform's own SMTP account: operators belong to no restaurant.
 */
@Service
public class OperatorAlertMailer implements OperatorAlertMail {

  /** Operators work across time zones, so the time is given in UTC. */
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
          .withZone(ZoneOffset.UTC);

  private final Mailer mailer;

  /**
   * Creates the alert mailer.
   *
   * @param mailer renders and sends the messages
   */
  public OperatorAlertMailer(Mailer mailer) {
    this.mailer = mailer;
  }

  @Override
  public void sendSecurityAlert(OperatorSecurityAlertMail mail) {
    mailer.send(
        new MailMessage(
            mail.to(),
            "Platform operator security alert",
            "operator-security-alert",
            Map.of(
                "name", mail.name(),
                "event", mail.event(),
                "operatorName", mail.operatorName(),
                "operatorEmail", mail.operatorEmail(),
                "actor", mail.actor(),
                "at", TIME.format(mail.at()))));
  }
}

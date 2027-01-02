package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OperatorAlertMail;
import dev.manish.dishpatch.identity.OperatorInvitationMail;
import dev.manish.dishpatch.identity.OperatorSecurityAlertMail;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Sends identity's operator security alerts and password links with the {@code
 * operator-security-alert}, {@code operator-invitation} and {@code operator-password-reset}
 * templates, through the platform's own SMTP account: operators belong to no restaurant.
 */
@Service
public class OperatorAlertMailer implements OperatorAlertMail {

  /** Operators work across time zones, so the time is given in UTC. */
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
          .withZone(ZoneOffset.UTC);

  private final Mailer mailer;
  private final Clock clock;

  /**
   * Creates the alert mailer.
   *
   * @param mailer renders and sends the messages
   * @param clock the time a link's remaining hours are counted from
   */
  public OperatorAlertMailer(Mailer mailer, Clock clock) {
    this.mailer = mailer;
    this.clock = clock;
  }

  @Override
  public void sendSecurityAlert(OperatorSecurityAlertMail mail) {
    mailer.send(
        MailMessage.toTeam(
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

  @Override
  public void sendInvitation(OperatorInvitationMail mail) {
    // Rounded, because the email goes out moments after the link was made for a whole number of
    // hours.
    long minutes = Duration.between(clock.instant(), mail.expiresAt()).toMinutes();
    long hours = Math.max(1, Math.round(minutes / 60.0));
    mailer.send(
        MailMessage.toTeam(
            mail.to(),
            mail.reset() ? "Choose a new password" : "You were added as a platform operator",
            mail.reset() ? "operator-password-reset" : "operator-invitation",
            Map.of("name", mail.name(), "role", mail.role(), "link", mail.link(), "hours", hours)));
  }
}

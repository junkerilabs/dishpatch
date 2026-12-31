package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.AccountExistsMail;
import dev.manish.dishpatch.identity.AccountMail;
import dev.manish.dishpatch.identity.EmailChangeMail;
import dev.manish.dishpatch.identity.EmailChangedMail;
import dev.manish.dishpatch.identity.EmailVerificationMail;
import dev.manish.dishpatch.identity.InvitationMail;
import dev.manish.dishpatch.identity.PasswordChangedMail;
import dev.manish.dishpatch.identity.PasswordResetMail;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Sends identity's account emails with the {@code password-reset}, {@code invitation}, {@code
 * password-changed}, {@code email-change}, {@code email-changed}, {@code email-verification} and
 * {@code account-exists} templates.
 */
@Service
public class AccountMailer implements AccountMail {

  private final Mailer mailer;

  /**
   * Creates the account mailer.
   *
   * @param mailer renders and sends the messages
   */
  public AccountMailer(Mailer mailer) {
    this.mailer = mailer;
  }

  @Override
  public void sendPasswordReset(PasswordResetMail mail) {
    long minutes = Math.max(1, Duration.between(Instant.now(), mail.expiresAt()).toMinutes());
    mailer.send(
        message(
            mail.guest(),
            mail.to(),
            "Reset your password",
            "password-reset",
            Map.of("name", mail.name(), "link", mail.link(), "minutes", minutes)));
  }

  @Override
  public void sendInvitation(InvitationMail mail) {
    long days = Math.max(1, Duration.between(Instant.now(), mail.expiresAt()).toDays());
    mailer.send(
        MailMessage.toTeam(
            mail.to(),
            "You're invited to join the team",
            "invitation",
            Map.of("name", mail.name(), "role", mail.role(), "link", mail.link(), "days", days)));
  }

  @Override
  public void sendPasswordChanged(PasswordChangedMail mail) {
    mailer.send(
        message(
            mail.guest(),
            mail.to(),
            "Your password was changed",
            "password-changed",
            Map.of("name", mail.name())));
  }

  @Override
  public void sendEmailChange(EmailChangeMail mail) {
    long hours = Math.max(1, Duration.between(Instant.now(), mail.expiresAt()).toHours());
    mailer.send(
        message(
            mail.guest(),
            mail.to(),
            "Confirm your new email address",
            "email-change",
            Map.of("name", mail.name(), "link", mail.link(), "hours", hours)));
  }

  @Override
  public void sendEmailChanged(EmailChangedMail mail) {
    mailer.send(
        message(
            mail.guest(),
            mail.to(),
            "Your sign-in email was changed",
            "email-changed",
            Map.of("name", mail.name())));
  }

  @Override
  public void sendEmailVerification(EmailVerificationMail mail) {
    long hours = Math.max(1, Duration.between(Instant.now(), mail.expiresAt()).toHours());
    mailer.send(
        message(
            mail.guest(),
            mail.to(),
            "Confirm your email address",
            "email-verification",
            Map.of("name", mail.name(), "link", mail.link(), "hours", hours)));
  }

  @Override
  public void sendAccountExists(AccountExistsMail mail) {
    long minutes = Math.max(1, Duration.between(Instant.now(), mail.expiresAt()).toMinutes());
    mailer.send(
        message(
            mail.guest(),
            mail.to(),
            "Someone tried to sign up with your email",
            "account-exists",
            Map.of("name", mail.name(), "link", mail.link(), "minutes", minutes)));
  }

  /** An email about an account: from the restaurant to its guest, from the platform to staff. */
  private static MailMessage message(
      boolean guest, String to, String subject, String template, Map<String, Object> variables) {
    return guest
        ? MailMessage.toGuest(to, subject, template, variables, null)
        : MailMessage.toTeam(to, subject, template, variables);
  }
}

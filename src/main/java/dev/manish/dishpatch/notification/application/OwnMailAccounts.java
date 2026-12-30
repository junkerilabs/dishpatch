package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.notification.infrastructure.SmtpSenders;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Service;

/**
 * An owner sets up the mail account their guests' emails come from. Nothing is saved until the
 * account passed a connection test, so guests' emails never move to one that cannot sign in.
 *
 * <p>The tests run in the request, unlike all other email: the owner waits for the answer.
 */
@Service
public class OwnMailAccounts {

  private final TenantMailSettingsService settings;
  private final SmtpSenders senders;
  private final Mailer mailer;
  private final OwnerContacts owners;

  /**
   * Creates the service.
   *
   * @param settings reads and saves the account
   * @param senders tests an account
   * @param mailer sends the test email
   * @param owners where to send it
   */
  OwnMailAccounts(
      TenantMailSettingsService settings,
      SmtpSenders senders,
      Mailer mailer,
      OwnerContacts owners) {
    this.settings = settings;
    this.senders = senders;
    this.mailer = mailer;
    this.owners = owners;
  }

  /**
   * The restaurant's account.
   *
   * @return the account without its password, or empty while the platform's is used
   */
  public Optional<MailSettingsView> get() {
    return settings.find();
  }

  /**
   * Tests an account and, when it works, sends guests' emails through it from now on. It may take
   * some seconds, while the mail server is tested.
   *
   * @param precondition the version the caller last read; 0 while there is no account
   * @param account the account as entered
   * @return the account now in use
   * @throws DomainException as {@link SmtpSenders#requireWorking} does when the test failed, or as
   *     {@link TenantMailSettingsService#save} does
   */
  public MailSettingsView save(IfMatch precondition, SaveMailSettings account) {
    senders.requireWorking(settings.candidate(precondition, account));
    return settings.save(precondition, account);
  }

  /** Forgets the account, with its password, so guests' emails go through the platform's again. */
  public void remove() {
    settings.remove();
  }

  /**
   * Sends an owner a test email the way a guest would get one.
   *
   * @param ownerId the signed-in owner
   * @throws DomainException with {@code NOT_FOUND} when there is no account to test, or as {@link
   *     SmtpSenders#refused} does when the email could not be sent
   */
  public void sendTest(UUID ownerId) {
    if (settings.find().isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No mail account is set up.");
    }
    String to =
        owners
            .activeOwner(ownerId)
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such owner."))
            .email();
    try {
      mailer.send(
          MailMessage.toGuest(to, "Your mail account works", "mail-account-test", Map.of(), null));
    } catch (MailException e) {
      throw SmtpSenders.refused(e);
    }
  }
}

package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.AccountEmailChanged;
import dev.manish.dishpatch.identity.domain.EmailChange;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserAccessChanged;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.EmailChangeRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Changing the signed-in user's email (KAN-63). The new address must be confirmed before anyone
 * signs in with it: asking sends a single-use link to the new address, and only following that link
 * switches the email. The old address is told when it happens.
 *
 * <p>Asking answers the same way when the new address already belongs to another account, so the
 * answer does not tell who has an account; no email is sent then.
 */
public class EmailChanges {

  private static final Logger LOG = LoggerFactory.getLogger(EmailChanges.class);
  private static final String EMAIL_CONSTRAINT = "uq_users_tenant_id_email";

  private final UserRepository users;
  private final EmailChangeRepository changes;
  private final AccountEmails emails;
  private final PasswordEncoder passwordEncoder;
  private final EmailChangeProperties properties;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param changes the email change table
   * @param emails schedules the confirmation email
   * @param passwordEncoder checks the current password
   * @param properties how long a link works
   * @param events tells other modules about the new address
   * @param clock the time source
   */
  public EmailChanges(
      UserRepository users,
      EmailChangeRepository changes,
      AccountEmails emails,
      PasswordEncoder passwordEncoder,
      EmailChangeProperties properties,
      ApplicationEventPublisher events,
      Clock clock) {
    this.users = users;
    this.changes = changes;
    this.emails = emails;
    this.passwordEncoder = passwordEncoder;
    this.properties = properties;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Cancels the user's unconfirmed email change when their password, roles or status change, or a
   * staff invitation takes the account over (KAN-241). Whoever asked for the change may no longer
   * hold the account, as when its real owner claims it back with a password reset, so their link
   * must not move the account to another address. Runs in the transaction that saved the user.
   *
   * @param event the change
   */
  @EventListener
  @Transactional
  public void onAccessChanged(UserAccessChanged event) {
    changes.deletePendingForUser(event.userId());
  }

  /**
   * Asks to change the signed-in user's email: emails a confirmation link to the new address, and
   * cancels any earlier request of the user.
   *
   * @param userId the signed-in user
   * @param newEmail the address to change to
   * @param currentPassword the password the user signs in with now
   * @throws DomainException with {@link IdentityErrorCode#CURRENT_PASSWORD_INCORRECT}, {@link
   *     IdentityErrorCode#EMAIL_UNCHANGED}, or {@link IdentityErrorCode#INVALID_CREDENTIALS} when
   *     the account is gone or disabled
   */
  @Transactional
  public void request(UUID userId, String newEmail, String currentPassword) {
    User user =
        users
            .findByIdAndStatus(userId, UserStatus.ACTIVE)
            .orElseThrow(() ->
                new DomainException(
                    IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue."));
    if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    String normalized = User.normalizeEmail(newEmail);
    if (normalized.equals(user.getEmail())) {
      throw new DomainException(
          IdentityErrorCode.EMAIL_UNCHANGED, "This is already the email you sign in with.");
    }
    // Before the address is looked up, and so also when it is taken: an earlier link that still
    // worked would tell the caller that the new address has an account.
    changes.deletePendingForUser(userId);
    if (users.findByEmail(normalized).isPresent()) {
      LOG.atInfo()
          .setMessage("Email change skipped: the address belongs to another account")
          .addKeyValue("userId", userId)
          .log();
      return;
    }
    Instant now = clock.instant();
    changes.save(
        new EmailChange(
            userId, user.getEmail(), normalized, now.plus(properties.tokenTimeToLive())));
    emails.scheduleEmailChange(userId, now);
    LOG.atInfo().setMessage("Email change requested").addKeyValue("userId", userId).log();
  }

  /**
   * Switches the email with the token from a confirmation link. Every session of the user ends;
   * they sign in again with the new address.
   *
   * @param token the token from the link
   * @throws DomainException with {@link IdentityErrorCode#INVALID_EMAIL_CHANGE_TOKEN} when the
   *     token is unknown, expired or used, the account is disabled or changed its email since, or
   *     the new address now belongs to another account
   */
  @Transactional
  public void confirm(String token) {
    Instant now = clock.instant();
    EmailChange change =
        changes
            .findLockedByTokenHash(OpaqueTokens.hash(token))
            .filter(c -> c.isPendingAt(now))
            .orElseThrow(EmailChanges::invalidToken);
    final User user =
        users
            .findByIdAndStatus(change.getUserId(), UserStatus.ACTIVE)
            .filter(u -> u.getEmail().equals(change.getOldEmail()))
            .orElseThrow(EmailChanges::invalidToken);
    if (users.findByEmail(change.getNewEmail()).isPresent()) {
      throw invalidToken();
    }
    // Marked used first: saving the user cancels the user's pending changes (onAccessChanged).
    change.markUsed(now);
    changes.save(change);
    final Optional<String> before = user.findEmail();
    user.changeEmail(change.getNewEmail(), now);
    // Someone else can take the address between the check above and here; their row wins.
    UniqueConstraints.save(
        () -> users.saveAndFlush(user), EMAIL_CONSTRAINT, EmailChanges::invalidToken);
    changes.deletePendingForUser(user.getId());
    before.ifPresent(from ->
        events.publishEvent(new AccountEmailChanged(user.getId(), from, change.getNewEmail())));
    LOG.atInfo().setMessage("Email changed").addKeyValue("userId", user.getId()).log();
  }

  /**
   * The refusal for a token that cannot change the email.
   *
   * @return the exception to throw
   */
  private static DomainException invalidToken() {
    return new DomainException(
        IdentityErrorCode.INVALID_EMAIL_CHANGE_TOKEN,
        "This link has expired or can no longer be used. Ask for a new one from your profile.");
  }
}

package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * Email verification for customer accounts (KAN-241): the link a new customer gets at sign-up,
 * confirming the address with it, asking for a new one, and telling an account's owner when someone
 * signs up with their address.
 *
 * <p>A verification link's token has its own purpose: it confirms the address and nothing else, so
 * it cannot set a password, and a reset link cannot be used here. Every email with a link counts
 * towards the same hourly cap as reset emails, so the endpoints cannot be used to flood an inbox.
 */
public class EmailVerifications {

  private static final Logger LOG = LoggerFactory.getLogger(EmailVerifications.class);
  private static final Duration EMAIL_WINDOW = Duration.ofHours(1);

  private final UserRepository users;
  private final PasswordResetTokenRepository tokens;
  private final AccountEmails emails;
  private final PasswordResetProperties resets;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param tokens the reset token table, which also holds verification tokens
   * @param emails schedules the emails
   * @param resets the hourly cap on emails with a link
   * @param events publishes audit events
   * @param clock the time source
   */
  public EmailVerifications(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      AccountEmails emails,
      PasswordResetProperties resets,
      ApplicationEventPublisher events,
      Clock clock) {
    this.users = users;
    this.tokens = tokens;
    this.emails = emails;
    this.resets = resets;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Sends the verification link to a customer who just signed up. Runs in the sign-up's
   * transaction, so a rolled-back sign-up sends nothing.
   *
   * @param user the new, saved user
   */
  public void signedUp(User user) {
    emails.scheduleVerification(user.getId(), clock.instant());
  }

  /**
   * Tells an account's owner that someone tried to sign up with its address, unless the account is
   * disabled or already had its hourly share of emails. The caller learns nothing either way.
   *
   * @param user the account whose address was used
   */
  public void signUpAttempted(User user) {
    if (user.getStatus() != UserStatus.ACTIVE) {
      return;
    }
    Instant now = clock.instant();
    if (overHourlyCap(user.getId(), now)) {
      LOG.atWarn()
          .setMessage("Account exists email skipped: hourly limit reached")
          .addKeyValue("userId", user.getId())
          .log();
      return;
    }
    emails.scheduleAccountExists(user.getId(), now);
    events.publishEvent(AuditEvent.onUser("DUPLICATE_SIGN_UP", user.getId()));
  }

  /**
   * Confirms the address with a verification link's token. The access token says the address is
   * confirmed from the next refresh or sign-in on.
   *
   * @param token the token from the link
   * @throws DomainException with {@link IdentityErrorCode#INVALID_VERIFICATION_TOKEN} when the
   *     token is unknown, expired or used, or its account is disabled
   */
  @Transactional
  public void verify(String token) {
    Instant now = clock.instant();
    PasswordResetToken found =
        tokens
            .findLockedByTokenHash(OpaqueTokens.hash(token))
            .filter(t -> t.getPurpose() == PasswordResetTokenPurpose.VERIFICATION)
            .filter(t -> t.getUsedAt().isEmpty() && t.getExpiresAt().isAfter(now))
            .orElseThrow(EmailVerifications::invalidToken);
    User user =
        users
            .findByIdAndStatus(found.getUserId(), UserStatus.ACTIVE)
            .orElseThrow(EmailVerifications::invalidToken);
    if (user.getEmailVerifiedAt().isEmpty()) {
      user.markEmailVerified(now);
      users.save(user);
      events.publishEvent(AuditEvent.onUser("EMAIL_VERIFIED", user.getId()));
    }
    // Only this link is spent: a password reset link sent meanwhile keeps working.
    found.markUsed(now);
    LOG.atInfo().setMessage("Email verified").addKeyValue("userId", user.getId()).log();
  }

  /**
   * Sends a signed-in user a new verification link; an older one keeps working until it expires or
   * the address is confirmed. Changes nothing when the address is already confirmed or the account
   * had its hourly share of emails.
   *
   * @param userId the signed-in user
   */
  @Transactional
  public void resend(UUID userId) {
    Instant now = clock.instant();
    users
        .findByIdAndStatus(userId, UserStatus.ACTIVE)
        .filter(user -> user.getEmailVerifiedAt().isEmpty())
        .filter(user -> !overHourlyCap(user.getId(), now))
        .ifPresent(user -> emails.scheduleVerification(user.getId(), now));
  }

  /** Whether the user already got as many emails with a link this hour as a reset allows. */
  private boolean overHourlyCap(UUID userId, Instant now) {
    return tokens.countByUserIdAndCreatedAtAfter(userId, now.minus(EMAIL_WINDOW))
        >= resets.maxEmailsPerHour();
  }

  /**
   * The refusal for a token that cannot confirm an address.
   *
   * @return the exception to throw
   */
  private static DomainException invalidToken() {
    return new DomainException(
        IdentityErrorCode.INVALID_VERIFICATION_TOKEN,
        "This confirmation link has expired or was already used. Ask for a new one.");
  }
}

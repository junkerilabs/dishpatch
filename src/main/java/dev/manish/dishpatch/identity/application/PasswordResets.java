package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.PasswordResetEmailRequest;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetEmailRequestRepository;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Forgotten passwords in the request's tenant: asking for a reset link, and choosing a new password
 * with it.
 *
 * <p>Asking never tells the caller whether the email has an account. A link is single-use, works
 * for {@link PasswordResetProperties#tokenTimeToLive()}, and one account gets at most {@link
 * PasswordResetProperties#maxEmailsPerHour()} of them an hour. The cap is reserved in the request
 * transaction, under the user's row lock (KAN-251), so concurrent requests cannot all pass it while
 * the email tasks are still queued. A reset ends every session of the user and clears any sign-in
 * lock; {@link AccountEmails} confirms it by email.
 */
public class PasswordResets {

  private static final Logger LOG = LoggerFactory.getLogger(PasswordResets.class);
  private static final Duration EMAIL_WINDOW = Duration.ofHours(1);

  private final UserRepository users;
  private final PasswordResetTokenRepository tokens;
  private final PasswordResetEmailRequestRepository requests;
  private final AccountEmails emails;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final SignInLockouts lockouts;
  private final PasswordResetProperties properties;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   * @param tokens the reset token table
   * @param requests accepted reset email requests, for the hourly cap
   * @param emails schedules the reset email
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder hashes the new password
   * @param lockouts clears a sign-in lock after a reset
   * @param properties the cap on reset emails
   * @param clock the time source
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern of the reset flow.
  public PasswordResets(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      PasswordResetEmailRequestRepository requests,
      AccountEmails emails,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      SignInLockouts lockouts,
      PasswordResetProperties properties,
      Clock clock) {
    this.users = users;
    this.tokens = tokens;
    this.requests = requests;
    this.emails = emails;
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.lockouts = lockouts;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Emails a reset link when the email belongs to an active account and the account has not had too
   * many links this hour. Returns the same way in every case.
   *
   * @param email the email the caller typed
   */
  @Transactional
  public void requestReset(String email) {
    Instant now = clock.instant();
    users
        .findByEmail(User.normalizeEmail(email))
        .filter(user -> user.getStatus() == UserStatus.ACTIVE)
        // The user's row lock serializes requests for one account, and the reservation row is
        // written before the email is scheduled, so the cap holds under concurrency (KAN-251).
        .filter(user -> users.lockById(user.getId()).isPresent())
        .filter(user -> users.findByIdAndStatus(user.getId(), UserStatus.ACTIVE).isPresent())
        .ifPresent(user -> {
          long recent =
              requests.countByUserIdAndCreatedAtAfter(user.getId(), now.minus(EMAIL_WINDOW));
          if (recent >= properties.maxEmailsPerHour()) {
            LOG.atWarn()
                .setMessage("Password reset email skipped: hourly limit reached")
                .addKeyValue("userId", user.getId())
                .log();
            return;
          }
          requests.save(new PasswordResetEmailRequest(user.getId()));
          emails.scheduleReset(user.getId(), now);
          LOG.atInfo()
              .setMessage("Password reset requested")
              .addKeyValue("userId", user.getId())
              .log();
        });
  }

  /**
   * Sets a new password with a reset link's token.
   *
   * @param token the token from the link
   * @param newPassword the chosen password
   * @throws DomainException with {@link IdentityErrorCode#INVALID_RESET_TOKEN} when the token is
   *     unknown, expired or used, or its account is disabled; or a password policy code
   */
  @Transactional
  public void reset(String token, String newPassword) {
    Instant now = clock.instant();
    String tokenHash = OpaqueTokens.hash(token);
    // The user's row before the token's: revoking an invitation deletes the user and then its
    // tokens, so locking the token first could deadlock with it.
    UUID userId =
        tokens
            .findUserIdByTokenHash(tokenHash)
            .flatMap(users::lockById)
            .orElseThrow(PasswordResets::invalidToken);
    final PasswordResetToken found =
        tokens
            .findLockedByTokenHash(tokenHash)
            .filter(t -> t.getPurpose().setsPassword())
            .filter(t -> t.getUsedAt().isEmpty() && t.getExpiresAt().isAfter(now))
            .orElseThrow(PasswordResets::invalidToken);
    passwordPolicy.check(newPassword);
    // Cleared before the user is loaded, so saving the user does not write the old lock back.
    lockouts.clear(userId);
    User user =
        users
            .findByIdAndStatus(userId, UserStatus.ACTIVE)
            .orElseThrow(PasswordResets::invalidToken);
    user.changePassword(passwordEncoder.encode(newPassword));
    // The link reached the inbox, which proves the address; an invited user's first password
    // is set this way.
    if (user.getEmailVerifiedAt().isEmpty()) {
      user.markEmailVerified(now);
    }
    users.save(user);
    found.markUsed(now);
    // The password changed and the address is proved, so every outstanding link dies, of any kind:
    // a reset link must not leave an invitation link (or the other way round) usable afterwards.
    for (PasswordResetTokenPurpose purpose : PasswordResetTokenPurpose.values()) {
      tokens.spendUnusedForUser(user.getId(), purpose, now);
    }
    LOG.atInfo().setMessage("Password reset").addKeyValue("userId", user.getId()).log();
  }

  /**
   * The refusal for a token that cannot reset a password.
   *
   * @return the exception to throw
   */
  private static DomainException invalidToken() {
    return new DomainException(
        IdentityErrorCode.INVALID_RESET_TOKEN,
        "This reset link has expired or was already used. Ask for a new one.");
  }
}

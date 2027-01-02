package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.AccountExistsMail;
import dev.manish.dishpatch.identity.EmailVerificationMail;
import dev.manish.dishpatch.identity.InvitationMail;
import dev.manish.dishpatch.identity.PasswordChangedMail;
import dev.manish.dishpatch.identity.PasswordResetMail;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds the account emails when their tasks run, in the task's tenant. An email with a link gets a
 * fresh token each time it is built, and every older unused token of the same purpose is spent, so
 * a retried task or a second request leaves only the newest link of that purpose working, while a
 * pending invitation survives a reset request and the other way round (KAN-251). An account-exists
 * link is a reset link. A verification link has a purpose of its own and cannot set a password.
 */
public class PasswordEmails {

  private static final PasswordResetTokenPurpose RESET = PasswordResetTokenPurpose.RESET;

  private static final Logger LOG = LoggerFactory.getLogger(PasswordEmails.class);

  /** The window of the hourly cap on emails with a link. */
  private static final Duration HOURLY_WINDOW = Duration.ofHours(1);

  private final UserRepository users;
  private final PasswordResetTokenRepository tokens;
  private final PasswordResetProperties properties;
  private final StorefrontLinks links;
  private final Clock clock;

  /**
   * Creates the builder.
   *
   * @param users the user table
   * @param tokens the reset token table
   * @param properties the reset page and how long a link works
   * @param links points each link at the restaurant's own domain
   * @param clock the time source
   */
  public PasswordEmails(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      PasswordResetProperties properties,
      StorefrontLinks links,
      Clock clock) {
    this.users = users;
    this.tokens = tokens;
    this.properties = properties;
    this.links = links;
    this.clock = clock;
  }

  /**
   * Issues a reset token and builds its email.
   *
   * @param userId the user who asked
   * @return the email, or empty when the user is gone or disabled
   */
  @Transactional
  public Optional<PasswordResetMail> issueReset(UUID userId) {
    Instant now = clock.instant();
    return lockedActiveUser(userId)
        .map(user -> {
          Link link = newLink(user, properties.url(), properties.tokenTimeToLive(), now, RESET);
          return new PasswordResetMail(
              user.getEmail(), user.getName(), link.url(), link.expiresAt(), user.isGuest());
        });
  }

  /**
   * Issues a verification token and builds the email that asks a new customer to confirm their
   * address (KAN-241). The token only confirms the address: the reset endpoint refuses it.
   *
   * @param userId the user who signed up or asked for a new link
   * @param verification the verification page and how long a link works
   * @return the email, or empty when the user is gone, disabled or already verified
   */
  @Transactional
  public Optional<EmailVerificationMail> issueVerification(
      UUID userId, EmailVerificationProperties verification) {
    Instant now = clock.instant();
    return lockedActiveUser(userId)
        .filter(user -> user.getEmailVerifiedAt().isEmpty())
        .filter(user -> underHourlyCap(user, now))
        .map(user -> {
          Link link =
              issueLink(
                  user,
                  verification.url(),
                  verification.tokenTimeToLive(),
                  now,
                  PasswordResetTokenPurpose.VERIFICATION);
          return new EmailVerificationMail(
              user.getEmail(), user.getName(), link.url(), link.expiresAt(), user.isGuest());
        });
  }

  /**
   * Issues a reset token and builds the notice that someone tried to sign up with the account's
   * address (KAN-241). The reset link is how the owner claims the account back if they lost the
   * password, or if someone else registered the address first and never confirmed it.
   *
   * @param userId the account's user
   * @return the email, or empty when the user is gone or disabled
   */
  @Transactional
  public Optional<AccountExistsMail> issueAccountExists(UUID userId) {
    Instant now = clock.instant();
    return lockedActiveUser(userId)
        .filter(user -> underHourlyCap(user, now))
        .map(user -> {
          Link link = newLink(user, properties.url(), properties.tokenTimeToLive(), now, RESET);
          return new AccountExistsMail(
              user.getEmail(), user.getName(), link.url(), link.expiresAt(), user.isGuest());
        });
  }

  /**
   * Issues an invitation token, a reset token that lives longer, and builds the invitation email.
   *
   * @param userId the invited user
   * @param invitations the invitation page and how long a link works
   * @return the email, or empty when the user is gone, disabled or no longer staff
   */
  @Transactional
  public Optional<InvitationMail> issueInvitation(UUID userId, InvitationProperties invitations) {
    Instant now = clock.instant();
    return lockedActiveUser(userId)
        // Not once it was withdrawn or answered.
        .filter(user -> user.getInvitedAt().isPresent())
        .flatMap(user -> user.getStaffRole().map(role -> invitation(user, role, invitations, now)));
  }

  private InvitationMail invitation(
      User user, Role role, InvitationProperties invitations, Instant now) {
    Link link =
        newLink(
            user,
            invitations.url(),
            invitations.tokenTimeToLive(),
            now,
            PasswordResetTokenPurpose.INVITATION);
    return new InvitationMail(
        user.getEmail(),
        user.getName(),
        role.name().toLowerCase(Locale.ROOT),
        link.url(),
        link.expiresAt());
  }

  /**
   * Spends the user's unused tokens and issues a new one, so only the newest link works.
   *
   * @param user the user the link is for
   * @param page the web app page the link opens
   * @param timeToLive how long the link works
   * @param now the time of issue
   * @return the link with the token in its {@code token} query parameter, and when it expires
   */
  private Link newLink(
      User user, URI page, Duration timeToLive, Instant now, PasswordResetTokenPurpose purpose) {
    tokens.spendUnusedForUser(user.getId(), purpose, now);
    return issueLink(user, page, timeToLive, now, purpose);
  }

  /**
   * Issues a new token and leaves the user's other tokens as they are.
   *
   * @param user the user the link is for
   * @param page the web app page the link opens, moved to the restaurant's own domain
   * @param timeToLive how long the link works
   * @param now the time of issue
   * @return the link with the token in its {@code token} query parameter, and when it expires
   */
  private Link issueLink(
      User user, URI page, Duration timeToLive, Instant now, PasswordResetTokenPurpose purpose) {
    String value = OpaqueTokens.generate();
    Instant expiresAt = now.plus(timeToLive);
    tokens.save(new PasswordResetToken(user.getId(), OpaqueTokens.hash(value), expiresAt, purpose));
    String url =
        UriComponentsBuilder.fromUri(links.page(page))
            .queryParam("token", value)
            .build()
            .toUriString();
    return new Link(url, expiresAt);
  }

  /**
   * Builds the confirmation of a password change.
   *
   * @param userId the user whose password changed
   * @return the email, or empty when the user is gone or disabled
   */
  @Transactional(readOnly = true)
  public Optional<PasswordChangedMail> passwordChanged(UUID userId) {
    return activeUser(userId)
        .map(user -> new PasswordChangedMail(user.getEmail(), user.getName(), user.isGuest()));
  }

  /**
   * Loads a user who may still sign in.
   *
   * @param userId the user
   * @return the user, or empty when gone or disabled
   */
  private Optional<User> activeUser(UUID userId) {
    return users.findByIdAndStatus(userId, UserStatus.ACTIVE);
  }

  /**
   * A link with a single-use token.
   *
   * @param url the page with the token in it
   * @param expiresAt when the token stops working
   */
  private record Link(String url, Instant expiresAt) {}

  /**
   * Whether the user got fewer emails with a link this hour than a reset allows. Checked again
   * here, with the user locked, because requests only schedule these emails: a burst of requests
   * all see the count from before any of their emails went out.
   */
  private boolean underHourlyCap(User user, Instant now) {
    boolean under =
        tokens.countByUserIdAndCreatedAtAfter(user.getId(), now.minus(HOURLY_WINDOW))
            < properties.maxEmailsPerHour();
    if (!under) {
      LOG.atWarn()
          .setMessage("Email with a link skipped: hourly limit reached")
          .addKeyValue("userId", user.getId())
          .log();
    }
    return under;
  }

  /**
   * Locks and loads a user who may still sign in, before their tokens change. Revoking an
   * invitation deletes the user and then its tokens, so taking the locks in the other order could
   * deadlock with it.
   *
   * @param userId the user
   * @return the user, or empty when gone or disabled
   */
  private Optional<User> lockedActiveUser(UUID userId) {
    return users.lockById(userId).flatMap(this::activeUser);
  }
}

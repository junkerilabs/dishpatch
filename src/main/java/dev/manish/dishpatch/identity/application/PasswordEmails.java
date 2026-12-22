package dev.manish.dishpatch.identity.application;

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
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds the account emails when their tasks run, in the task's tenant. A reset email gets a fresh
 * token each time it is built, and every older unused token of the same purpose is spent, so a
 * retried task or a second request leaves only the newest link of that purpose working, while a
 * pending invitation survives a reset request and the other way round (KAN-251).
 */
public class PasswordEmails {

  private final UserRepository users;
  private final PasswordResetTokenRepository tokens;
  private final PasswordResetProperties properties;
  private final Clock clock;

  /**
   * Creates the builder.
   *
   * @param users the user table
   * @param tokens the reset token table
   * @param properties the reset page and how long a link works
   * @param clock the time source
   */
  public PasswordEmails(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      PasswordResetProperties properties,
      Clock clock) {
    this.users = users;
    this.tokens = tokens;
    this.properties = properties;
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
          tokens.spendUnusedForUser(userId, PasswordResetTokenPurpose.RESET, now);
          String value = OpaqueTokens.generate();
          Instant expiresAt = now.plus(properties.tokenTimeToLive());
          tokens.save(
              new PasswordResetToken(
                  userId, OpaqueTokens.hash(value), expiresAt, PasswordResetTokenPurpose.RESET));
          String link =
              UriComponentsBuilder.fromUri(properties.url())
                  .queryParam("token", value)
                  .build()
                  .toUriString();
          return new PasswordResetMail(user.getEmail(), user.getName(), link, expiresAt);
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
        .flatMap(user -> user.getStaffRole().map(role -> invitation(user, role, invitations, now)));
  }

  private InvitationMail invitation(
      User user, Role role, InvitationProperties invitations, Instant now) {
    tokens.spendUnusedForUser(user.getId(), PasswordResetTokenPurpose.INVITATION, now);
    String value = OpaqueTokens.generate();
    Instant expiresAt = now.plus(invitations.tokenTimeToLive());
    tokens.save(
        new PasswordResetToken(
            user.getId(),
            OpaqueTokens.hash(value),
            expiresAt,
            PasswordResetTokenPurpose.INVITATION));
    String link =
        UriComponentsBuilder.fromUri(invitations.url())
            .queryParam("token", value)
            .build()
            .toUriString();
    return new InvitationMail(
        user.getEmail(), user.getName(), role.name().toLowerCase(Locale.ROOT), link, expiresAt);
  }

  /**
   * Builds the confirmation of a password change.
   *
   * @param userId the user whose password changed
   * @return the email, or empty when the user is gone or disabled
   */
  @Transactional(readOnly = true)
  public Optional<PasswordChangedMail> passwordChanged(UUID userId) {
    return activeUser(userId).map(user -> new PasswordChangedMail(user.getEmail(), user.getName()));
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

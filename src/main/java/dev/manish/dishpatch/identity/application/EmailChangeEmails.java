package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.EmailChangeMail;
import dev.manish.dishpatch.identity.EmailChangedMail;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.EmailChangeRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds the email change emails when their tasks run, in the task's tenant. A confirmation email
 * gets a fresh token each time it is built, so a retried task leaves only the newest link working.
 */
public class EmailChangeEmails {

  private final UserRepository users;
  private final EmailChangeRepository changes;
  private final EmailChangeProperties properties;
  private final StorefrontLinks links;
  private final Clock clock;

  /**
   * Creates the builder.
   *
   * @param users the user table
   * @param changes the email change table
   * @param properties the confirmation page
   * @param links points each link at the restaurant's own domain
   * @param clock the time source
   */
  public EmailChangeEmails(
      UserRepository users,
      EmailChangeRepository changes,
      EmailChangeProperties properties,
      StorefrontLinks links,
      Clock clock) {
    this.users = users;
    this.changes = changes;
    this.properties = properties;
    this.links = links;
    this.clock = clock;
  }

  /**
   * Issues a token for the user's newest waiting request and builds its email to the new address.
   *
   * @param userId the user who asked
   * @return the email, or empty when the user is gone or disabled, or nothing waits any more
   */
  @Transactional
  public Optional<EmailChangeMail> issueConfirmation(UUID userId) {
    Instant now = clock.instant();
    return activeUser(userId)
        .flatMap(user ->
            changes
                .findFirstByUserIdAndUsedAtIsNullOrderByCreatedAtDesc(userId)
                .filter(change -> change.isPendingAt(now))
                .map(change -> {
                  String value = OpaqueTokens.generate();
                  change.issueToken(OpaqueTokens.hash(value));
                  changes.save(change);
                  String link =
                      UriComponentsBuilder.fromUri(links.page(properties.url()))
                          .queryParam("token", value)
                          .build()
                          .toUriString();
                  return new EmailChangeMail(
                      change.getNewEmail(),
                      user.getName(),
                      link,
                      change.getExpiresAt(),
                      user.isGuest());
                }));
  }

  /**
   * Builds the notice to the address the user signed in with before their newest confirmed change.
   *
   * @param userId the user whose email changed
   * @return the email, or empty when the user is gone or disabled, or the change was cleaned up
   */
  @Transactional(readOnly = true)
  public Optional<EmailChangedMail> emailChanged(UUID userId) {
    return activeUser(userId)
        .flatMap(user ->
            changes
                .findFirstByUserIdAndUsedAtIsNotNullOrderByUsedAtDesc(userId)
                .map(change ->
                    new EmailChangedMail(change.getOldEmail(), user.getName(), user.isGuest())));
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
}

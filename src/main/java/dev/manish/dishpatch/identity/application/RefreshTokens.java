package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.RefreshTokenReused;
import dev.manish.dishpatch.identity.domain.UserAccessChanged;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;

/** Tenant users' sign-in sessions, held as rotating refresh tokens ({@link TokenFamilies}). */
public class RefreshTokens {

  private static final Logger LOG = LoggerFactory.getLogger(RefreshTokens.class);

  private final RefreshTokenRepository tokens;
  private final TokenFamilies families;
  private final SignInProperties properties;
  private final Clock clock;

  /**
   * Sign-in sessions.
   *
   * @param tokens the refresh token table
   * @param events where a reused token is reported for the audit log
   * @param properties how long a token stays valid and the reuse grace window
   * @param clock the time tokens are issued and checked
   */
  public RefreshTokens(
      RefreshTokenRepository tokens,
      ApplicationEventPublisher events,
      SignInProperties properties,
      Clock clock) {
    this.tokens = tokens;
    this.properties = properties;
    this.clock = clock;
    this.families =
        new TokenFamilies(
            new TokenFamilies.Store() {
              @Override
              public Optional<RefreshToken> findLocked(String tokenHash) {
                return tokens.findLockedByTokenHash(tokenHash);
              }

              @Override
              public void save(
                  UUID userId,
                  UUID familyId,
                  String tokenHash,
                  Instant expiresAt,
                  Instant familyExpiresAt) {
                tokens.save(
                    new RefreshToken(userId, familyId, tokenHash, expiresAt, familyExpiresAt));
              }

              @Override
              public void revokeFamily(UUID familyId, Instant now) {
                tokens.revokeFamily(familyId, now);
              }
            },
            properties.refreshTokenTimeToLive(),
            properties.refreshTokenReuseGrace(),
            clock,
            (userId, familyId) -> {
              LOG.warn("Refresh token reused; ended session {} of user {}", familyId, userId);
              events.publishEvent(new RefreshTokenReused(userId, familyId));
            });
  }

  /**
   * Starts a session for a user who just signed in.
   *
   * @param user the user
   * @return the token value for the cookie and when it expires
   */
  @Transactional
  public IssuedRefreshToken startSession(SignInUser user) {
    return families.start(
        user.getId(),
        user.isStaff()
            ? properties.staffAbsoluteSessionTimeToLive()
            : properties.customerAbsoluteSessionTimeToLive());
  }

  /**
   * Exchanges a token for the next one in its family.
   *
   * @param value the token value from the cookie
   * @return the next token and whose session it is, or empty when the token is unknown, expired,
   *     revoked, or was reused
   */
  @Transactional
  public Optional<Rotation> rotate(String value) {
    return families.rotate(value);
  }

  /**
   * Ends the session a token belongs to; an unknown token is ignored.
   *
   * @param value the token value from the cookie
   */
  @Transactional
  public void endSession(String value) {
    families.end(value);
  }

  /**
   * Ends a session.
   *
   * @param familyId the session
   */
  @Transactional
  public void endSession(UUID familyId) {
    families.end(familyId);
  }

  /**
   * Ends every session of a user.
   *
   * @param userId the user
   */
  @Transactional
  public void endAllSessions(UUID userId) {
    tokens.revokeAllForUser(userId, clock.instant());
  }

  /**
   * Ends every session of a user whose password, roles or status changed.
   *
   * @param event the change
   */
  @EventListener
  @Transactional
  public void onAccessChanged(UserAccessChanged event) {
    endAllSessions(event.userId());
  }

  /**
   * A new refresh token. {@link #toString()} leaves the value out, so it never reaches a log.
   *
   * @param value the random value; never logged
   * @param expiresAt when it stops being accepted
   */
  public record IssuedRefreshToken(String value, Instant expiresAt) {

    @Override
    public String toString() {
      return "IssuedRefreshToken[expiresAt=" + expiresAt + "]";
    }
  }

  /**
   * A successful exchange.
   *
   * @param subjectId whose session it is: the user or operator id
   * @param familyId the session
   * @param next the token that replaces the presented one
   */
  public record Rotation(UUID subjectId, UUID familyId, IssuedRefreshToken next) {}
}

package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.RefreshTokenReused;
import dev.manish.dishpatch.identity.domain.SessionsEnded;
import dev.manish.dishpatch.identity.domain.UserAccessChanged;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant users' sign-in sessions, held as rotating refresh tokens ({@link TokenFamilies}). Browsers
 * and apps have their own kind of token (KAN-364).
 */
public class RefreshTokens {

  private static final Logger LOG = LoggerFactory.getLogger(RefreshTokens.class);

  /** What an app's token starts with, so the browser's endpoint refuses it. */
  private static final String APP_PREFIX = "app.";

  private final RefreshTokenRepository tokens;
  private final ApplicationEventPublisher events;
  private final TokenFamilies browsers;
  private final TokenFamilies apps;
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
    this.events = events;
    this.properties = properties;
    this.clock = clock;
    TokenFamilies.Store store = new UserTokens(tokens);
    BiConsumer<UUID, UUID> onReuse =
        (userId, familyId) -> {
          LOG.warn("Refresh token reused; ended session {} of user {}", familyId, userId);
          events.publishEvent(new RefreshTokenReused(userId, familyId));
        };
    this.browsers = families(store, "", properties, clock, onReuse);
    this.apps = families(store, APP_PREFIX, properties, clock, onReuse);
  }

  private static TokenFamilies families(
      TokenFamilies.Store store,
      String prefix,
      SignInProperties properties,
      Clock clock,
      BiConsumer<UUID, UUID> onReuse) {
    return new TokenFamilies(
        store,
        prefix,
        properties.refreshTokenTimeToLive(),
        properties.refreshTokenReuseGrace(),
        clock,
        onReuse);
  }

  /**
   * Starts a session for a user who just signed in.
   *
   * @param user the user
   * @param kind where the session lives
   * @return the token value and when it expires
   */
  @Transactional
  public IssuedRefreshToken startSession(SignInUser user, SessionKind kind) {
    return of(kind).start(user.getId(), longest(user, kind));
  }

  private Duration longest(SignInUser user, SessionKind kind) {
    if (kind == SessionKind.APP) {
      return properties.appAbsoluteSessionTimeToLive();
    }
    return user.isStaff()
        ? properties.staffAbsoluteSessionTimeToLive()
        : properties.customerAbsoluteSessionTimeToLive();
  }

  private TokenFamilies of(SessionKind kind) {
    return kind == SessionKind.APP ? apps : browsers;
  }

  /**
   * Exchanges a token for the next one in its family.
   *
   * @param value the token value
   * @param kind where the session lives
   * @return the next token and whose session it is, or empty when the token is unknown, of another
   *     kind, expired, revoked, or was reused
   */
  @Transactional
  public Optional<Rotation> rotate(String value, SessionKind kind) {
    return of(kind).rotate(value);
  }

  /**
   * Ends the session a token belongs to; an unknown token is ignored.
   *
   * @param value the token value
   * @param kind where the session lives
   */
  @Transactional
  public void endSession(String value, SessionKind kind) {
    of(kind).end(value);
  }

  /**
   * Ends a session.
   *
   * @param familyId the session
   */
  @Transactional
  public void endSession(UUID familyId) {
    tokens.revokeFamily(familyId, clock.instant());
  }

  /**
   * Ends every session of a user.
   *
   * @param userId the user
   */
  @Transactional
  public void endAllSessions(UUID userId) {
    tokens.revokeAllForUser(userId, clock.instant());
    events.publishEvent(new SessionsEnded(userId));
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

  /** Every person's tokens in the refresh token table, whatever their kind. */
  private record UserTokens(RefreshTokenRepository tokens) implements TokenFamilies.Store {

    @Override
    public Optional<RefreshToken> findLocked(String tokenHash) {
      return tokens.findLockedByTokenHash(tokenHash);
    }

    @Override
    public void save(
        UUID userId, UUID familyId, String tokenHash, Instant expiresAt, Instant familyExpiresAt) {
      tokens.save(new RefreshToken(userId, familyId, tokenHash, expiresAt, familyExpiresAt));
    }

    @Override
    public void revokeFamily(UUID familyId, Instant now) {
      tokens.revokeFamily(familyId, now);
    }
  }
}

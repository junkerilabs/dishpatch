package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.RefreshTokenReused;
import dev.manish.dishpatch.identity.domain.UserAccessChanged;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sign-in sessions held as refresh tokens: 32 random bytes the client keeps in a cookie, stored
 * only as their SHA-256 hash. Each refresh exchanges the token for a new one in the same family. A
 * token presented again after it was exchanged ends the whole family, because only a copy could
 * still be using it; within a short grace window it is taken as a second tab refreshing at the same
 * moment.
 */
public class RefreshTokens {

  private static final Logger LOG = LoggerFactory.getLogger(RefreshTokens.class);
  private static final int TOKEN_BYTES = 32;

  private final RefreshTokenRepository tokens;
  private final ApplicationEventPublisher events;
  private final Duration timeToLive;
  private final Duration reuseGrace;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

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
    this.timeToLive = properties.refreshTokenTimeToLive();
    this.reuseGrace = properties.refreshTokenReuseGrace();
    this.clock = clock;
  }

  /**
   * Starts a new session for a user who just signed in.
   *
   * @param user the user
   * @return the token value for the cookie and when it expires
   */
  @Transactional
  public IssuedRefreshToken startSession(SignInUser user) {
    return issue(user.getId(), UUID.randomUUID(), clock.instant());
  }

  /**
   * Exchanges a presented token for the next one in its session. Commits even when it refuses, so a
   * session ended because of reuse stays ended.
   *
   * @param value the token value from the cookie
   * @return the next token and whose session it is, or empty when the token is unknown, expired,
   *     revoked or reused
   */
  @Transactional
  public Optional<Rotation> rotate(String value) {
    Instant now = clock.instant();
    Optional<RefreshToken> found = tokens.findLockedByTokenHash(hash(value));
    if (found.isEmpty()) {
      return Optional.empty();
    }
    RefreshToken token = found.get();
    if (token.getRevokedAt().isPresent() || !now.isBefore(token.getExpiresAt())) {
      return Optional.empty();
    }
    Optional<Instant> usedAt = token.getUsedAt();
    if (usedAt.isPresent() && now.isAfter(usedAt.get().plus(reuseGrace))) {
      tokens.revokeFamily(token.getFamilyId(), now);
      LOG.warn(
          "Refresh token reused; ended session {} of user {}",
          token.getFamilyId(),
          token.getUserId());
      events.publishEvent(new RefreshTokenReused(token.getUserId(), token.getFamilyId()));
      return Optional.empty();
    }
    if (usedAt.isEmpty()) {
      token.markUsed(now);
    }
    IssuedRefreshToken next = issue(token.getUserId(), token.getFamilyId(), now);
    return Optional.of(new Rotation(token.getUserId(), token.getFamilyId(), next));
  }

  /**
   * Ends the session a token belongs to, on logout. An unknown token changes nothing.
   *
   * @param value the token value from the cookie
   */
  @Transactional
  public void endSession(String value) {
    tokens
        .findByTokenHash(hash(value))
        .ifPresent(token -> tokens.revokeFamily(token.getFamilyId(), clock.instant()));
  }

  /**
   * Ends one session by its id.
   *
   * @param familyId the session
   */
  @Transactional
  public void endSession(UUID familyId) {
    tokens.revokeFamily(familyId, clock.instant());
  }

  /**
   * Ends every session of a user, on logout everywhere.
   *
   * @param userId the user
   */
  @Transactional
  public void endAllSessions(UUID userId) {
    tokens.revokeAllForUser(userId, clock.instant());
  }

  /**
   * Ends every session of a user whose password, roles or status changed. Runs inside the
   * transaction that saved the change, so both commit or neither does.
   *
   * @param event the change
   */
  @EventListener
  @Transactional
  public void onAccessChanged(UserAccessChanged event) {
    endAllSessions(event.userId());
  }

  /**
   * Creates and stores a new refresh token in a family.
   *
   * @param userId the user the token signs in
   * @param familyId the session the token belongs to
   * @param now the time of issue
   * @return the token value for the client and when it expires
   */
  private IssuedRefreshToken issue(UUID userId, UUID familyId, Instant now) {
    byte[] bytes = new byte[TOKEN_BYTES];
    random.nextBytes(bytes);
    String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    Instant expiresAt = now.plus(timeToLive);
    tokens.save(new RefreshToken(userId, familyId, hash(value), expiresAt));
    return new IssuedRefreshToken(value, expiresAt);
  }

  /**
   * The stored form of a token value.
   *
   * @param value the value the client holds
   * @return its SHA-256 hash as 64 lower-case hex digits
   */
  static String hash(String value) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required on every Java platform", e);
    }
  }

  /**
   * A refresh token as handed to the client.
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
   * The result of a refresh.
   *
   * @param userId whose session it is
   * @param familyId the session
   * @param next the token that replaces the presented one
   */
  public record Rotation(UUID userId, UUID familyId, IssuedRefreshToken next) {}
}

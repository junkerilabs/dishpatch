package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.RefreshToken;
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
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues refresh tokens: 32 random bytes the client keeps in a cookie, stored only as their SHA-256
 * hash. Rotation, reuse detection and logout come with KAN-60.
 */
public class RefreshTokens {

  private static final int TOKEN_BYTES = 32;

  private final RefreshTokenRepository tokens;
  private final Duration timeToLive;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  /**
   * Issues refresh tokens.
   *
   * @param tokens the refresh token table
   * @param properties how long a token stays valid
   * @param clock the time a token is issued
   */
  public RefreshTokens(RefreshTokenRepository tokens, SignInProperties properties, Clock clock) {
    this.tokens = tokens;
    this.timeToLive = properties.refreshTokenTimeToLive();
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
    byte[] bytes = new byte[TOKEN_BYTES];
    random.nextBytes(bytes);
    String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    Instant expiresAt = clock.instant().plus(timeToLive);
    tokens.save(new RefreshToken(user.getId(), UUID.randomUUID(), hash(value), expiresAt));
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
}

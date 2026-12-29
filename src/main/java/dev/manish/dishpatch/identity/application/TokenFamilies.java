package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.RefreshTokens.IssuedRefreshToken;
import dev.manish.dishpatch.identity.application.RefreshTokens.Rotation;
import dev.manish.dishpatch.identity.domain.RotatingToken;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Refresh token rotation, shared by tenant users' and platform operators' sessions. A token is 32
 * random bytes the client keeps in a cookie, stored only as its SHA-256 hash. Each refresh
 * exchanges it for a new one in the same family. A token presented again after it was exchanged
 * ends the whole family, because only a copy could still be using it; within a short grace window
 * it is taken as a second tab refreshing at the same moment.
 *
 * <p>A family also has an absolute lifetime (KAN-250): refreshing can never extend it past the
 * family's expiry, so a stolen refresh token cannot be kept alive forever by active use.
 *
 * <p>Tokens of different kinds can share a store. Each kind has its own prefix, which is part of
 * the hashed value, so a token of one kind is unknown to the others (KAN-364).
 *
 * <p>Callers run each method in a transaction.
 */
final class TokenFamilies {

  /** Where one kind of token is stored. */
  interface Store {

    /**
     * Finds a token by its hash and locks it, so two exchanges of one token cannot both win.
     *
     * @param tokenHash the SHA-256 hash, in hex
     * @return the token, or empty
     */
    Optional<? extends RotatingToken> findLocked(String tokenHash);

    /**
     * Stores a new token.
     *
     * @param subjectId who it signs in
     * @param familyId the session
     * @param tokenHash the SHA-256 hash, in hex
     * @param expiresAt when it stops working
     * @param familyExpiresAt when the whole session stops, however actively it refreshes
     */
    void save(
        UUID subjectId,
        UUID familyId,
        String tokenHash,
        Instant expiresAt,
        Instant familyExpiresAt);

    /**
     * Ends a session.
     *
     * @param familyId the session
     * @param now the time it ends
     */
    void revokeFamily(UUID familyId, Instant now);
  }

  /** Ends a prefix. Random values are URL-safe Base64, which never holds one. */
  private static final char PREFIX_END = '.';

  private final Store store;
  private final String prefix;
  private final Duration timeToLive;
  private final Duration reuseGrace;
  private final Clock clock;
  private final BiConsumer<UUID, UUID> onReuse;

  /**
   * Rotation over one store.
   *
   * @param store where the tokens are kept
   * @param prefix what every value of this kind starts with, ending in a full stop, or empty
   * @param timeToLive how long a token stays valid
   * @param reuseGrace how long an exchanged token is still taken as a parallel refresh
   * @param clock the time tokens are issued and checked
   * @param onReuse told the subject and the session when a stolen copy ends a session
   */
  TokenFamilies(
      Store store,
      String prefix,
      Duration timeToLive,
      Duration reuseGrace,
      Clock clock,
      BiConsumer<UUID, UUID> onReuse) {
    this.store = store;
    this.prefix = prefix;
    this.timeToLive = timeToLive;
    this.reuseGrace = reuseGrace;
    this.clock = clock;
    this.onReuse = onReuse;
  }

  /**
   * Starts a session.
   *
   * @param subjectId who signed in
   * @param absoluteTimeToLive the longest the session family can live, however actively it
   *     refreshes (KAN-250)
   * @return the token value for the cookie and when it expires
   */
  IssuedRefreshToken start(UUID subjectId, Duration absoluteTimeToLive) {
    Instant now = clock.instant();
    return issue(subjectId, UUID.randomUUID(), now, now.plus(absoluteTimeToLive));
  }

  /**
   * Exchanges a token for the next one in its family.
   *
   * @param value the token value from the cookie
   * @return the next token and whose session it is, or empty when the token is unknown, expired,
   *     revoked, or was reused
   */
  Optional<Rotation> rotate(String value) {
    Instant now = clock.instant();
    Optional<? extends RotatingToken> found = find(value);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    RotatingToken token = found.get();
    if (token.getRevokedAt().isPresent() || !now.isBefore(token.getExpiresAt())) {
      return Optional.empty();
    }
    if (!now.isBefore(token.getFamilyExpiresAt())) {
      // The family's absolute lifetime ran out (KAN-250): end it and force a full sign-in.
      store.revokeFamily(token.getFamilyId(), now);
      return Optional.empty();
    }
    Optional<Instant> usedAt = token.getUsedAt();
    if (usedAt.isPresent() && now.isAfter(usedAt.get().plus(reuseGrace))) {
      store.revokeFamily(token.getFamilyId(), now);
      onReuse.accept(token.getSubjectId(), token.getFamilyId());
      return Optional.empty();
    }
    if (usedAt.isEmpty()) {
      token.markUsed(now);
    }
    IssuedRefreshToken next =
        issue(token.getSubjectId(), token.getFamilyId(), now, token.getFamilyExpiresAt());
    return Optional.of(new Rotation(token.getSubjectId(), token.getFamilyId(), next));
  }

  /**
   * Ends the session a token belongs to; an unknown token is ignored.
   *
   * @param value the token value from the cookie
   */
  void end(String value) {
    find(value).ifPresent(token -> store.revokeFamily(token.getFamilyId(), clock.instant()));
  }

  /**
   * Ends a session.
   *
   * @param familyId the session
   */
  void end(UUID familyId) {
    store.revokeFamily(familyId, clock.instant());
  }

  /** Finds and locks a token of this kind; one of another kind is as good as unknown. */
  private Optional<? extends RotatingToken> find(String value) {
    boolean ours = value.substring(0, value.indexOf(PREFIX_END) + 1).equals(prefix);
    return ours ? store.findLocked(OpaqueTokens.hash(value)) : Optional.empty();
  }

  private IssuedRefreshToken issue(
      UUID subjectId, UUID familyId, Instant now, Instant familyExpiresAt) {
    String value = prefix + OpaqueTokens.generate();
    Instant slidingExpiry = now.plus(timeToLive);
    Instant expiresAt = slidingExpiry.isBefore(familyExpiresAt) ? slidingExpiry : familyExpiresAt;
    store.save(subjectId, familyId, OpaqueTokens.hash(value), expiresAt, familyExpiresAt);
    return new IssuedRefreshToken(value, expiresAt);
  }
}

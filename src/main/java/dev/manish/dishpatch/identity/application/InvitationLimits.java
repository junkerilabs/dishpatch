package dev.manish.dishpatch.identity.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;
import java.util.UUID;

/**
 * Caps invitation emails (KAN-252): a restaurant sends at most {@link
 * InvitationProperties#maxPerDay()} a day, and one pending invitation is resent at most {@link
 * InvitationProperties#maxResendsPerHour()} times an hour. Owners' invitations and platform
 * operators' onboarding invitations have separate daily buckets, so an operator can still invite a
 * restaurant's first owner while the restaurant's own staff have used up their day. A token is
 * taken atomically when the invitation is accepted, before the email is scheduled.
 *
 * <p>Known shortcut: the buckets live in this instance's memory, like the rate limits (KAN-294).
 */
final class InvitationLimits {

  private static final Duration DAY = Duration.ofDays(1);
  private static final Duration HOUR = Duration.ofHours(1);
  private static final long MAX_BUCKETS = 100_000;

  private final InvitationProperties properties;
  private final Cache<String, Bucket> buckets =
      Caffeine.newBuilder().maximumSize(MAX_BUCKETS).expireAfterAccess(DAY).build();

  /**
   * Creates the caps.
   *
   * @param properties the daily and hourly limits
   */
  InvitationLimits(InvitationProperties properties) {
    this.properties = properties;
  }

  /**
   * Takes one new invitation from the restaurant's day.
   *
   * @param tenantId the restaurant
   * @param byPlatform whether a platform operator sends it
   * @throws DomainException with {@code INVITATION_RATE_LIMITED} when the day's invitations are
   *     used
   */
  void takeInvitation(UUID tenantId, boolean byPlatform) {
    String key = "%s:%s".formatted(byPlatform ? "platform" : "tenant", tenantId);
    if (!bucket(key, properties.maxPerDay(), DAY).tryConsume(1)) {
      throw new DomainException(
          IdentityErrorCode.INVITATION_RATE_LIMITED,
          "Too many invitations were sent today. Try again later.");
    }
  }

  /**
   * Takes one resend of a pending invitation.
   *
   * @param userId the invited person
   * @throws DomainException with {@code INVITATION_RATE_LIMITED} when it was resent too often
   */
  void takeResend(UUID userId) {
    if (!bucket("resend:%s".formatted(userId), properties.maxResendsPerHour(), HOUR)
        .tryConsume(1)) {
      throw new DomainException(
          IdentityErrorCode.INVITATION_RATE_LIMITED,
          "This invitation was resent too often. Try again later.");
    }
  }

  private Bucket bucket(String key, int capacity, Duration period) {
    return buckets.get(
        key,
        ignored ->
            Bucket.builder()
                .addLimit(
                    Bandwidth.builder().capacity(capacity).refillGreedy(capacity, period).build())
                .build());
  }
}

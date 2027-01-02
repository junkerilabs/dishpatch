package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.shared.ratelimit.RateLimitBuckets;
import io.github.bucket4j.Bandwidth;
import java.time.Duration;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Caps the emails that go to an address somebody typed, without proof that it is theirs: the
 * confirmations of the public forms, and a receipt sent from the counter. The limits per caller do
 * not hold back many callers who name one inbox.
 *
 * <p>Counted in the database across every restaurant, under a hash of the address.
 */
@Component
public class RecipientLimit {

  /** Enough for a guest who writes to a few places, or a table that splits its bill. */
  static final int EMAILS_PER_HOUR = 10;

  private static final Bandwidth LIMIT =
      RateLimitBuckets.evenly(EMAILS_PER_HOUR, Duration.ofHours(1));

  private final RateLimitBuckets buckets;

  /**
   * Creates the limit.
   *
   * @param buckets keeps the counts
   */
  RecipientLimit(RateLimitBuckets buckets) {
    this.buckets = buckets;
  }

  /**
   * Takes one email from what an address may get.
   *
   * @param email the address, in any letter case
   * @return whether it may go out
   */
  public boolean take(String email) {
    return buckets
        .bucket("email-to|%s".formatted(email.strip().toLowerCase(Locale.ROOT)), LIMIT)
        .tryConsume(1);
  }
}

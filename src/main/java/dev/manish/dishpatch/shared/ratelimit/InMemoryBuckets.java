package dev.manish.dishpatch.shared.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;

/**
 * Buckets in this instance's memory: not shared with another instance, and full after a restart.
 */
public final class InMemoryBuckets implements RateLimitBuckets {

  /** Most buckets kept at once; the least recently used go first beyond this. */
  private static final long MAX_BUCKETS = 100_000;

  private final Cache<String, Bucket> buckets;

  /**
   * Creates the store.
   *
   * @param longestPeriod the longest period of any limit kept here. A bucket left alone that long
   *     is full again, so dropping it then loses nothing
   */
  public InMemoryBuckets(Duration longestPeriod) {
    this.buckets =
        Caffeine.newBuilder().maximumSize(MAX_BUCKETS).expireAfterAccess(longestPeriod).build();
  }

  @Override
  public Bucket bucket(String key, Bandwidth limit) {
    return buckets.get(key, unused -> Bucket.builder().addLimit(limit).build());
  }
}

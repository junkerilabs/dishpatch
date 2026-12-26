package dev.manish.dishpatch.shared.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;

/** Hands out Bucket4j token buckets by key. */
public interface RateLimitBuckets {

  /**
   * The bucket of a key, full when it was not used before.
   *
   * @param key what is counted, such as a policy and a client address; unique per kind of limit
   * @param limit how many tokens the bucket holds and how they come back
   * @return the bucket
   */
  Bucket bucket(String key, Bandwidth limit);

  /**
   * A limit whose tokens come back evenly over the period.
   *
   * @param capacity uses allowed per period, which is also the largest burst
   * @param period how long an empty bucket takes to fill
   * @return the limit
   */
  static Bandwidth evenly(int capacity, Duration period) {
    return Bandwidth.builder().capacity(capacity).refillGreedy(capacity, period).build();
  }
}

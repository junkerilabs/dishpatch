package dev.manish.dishpatch.shared.ratelimit;

import dev.manish.dishpatch.shared.security.OpaqueTokens;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.jdbc.PrimaryKeyMapper;
import io.github.bucket4j.postgresql.Bucket4jPostgreSQL;
import io.github.bucket4j.postgresql.PostgreSQLSelectForUpdateBasedProxyManager;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.stereotype.Component;

/**
 * Buckets in the {@code rate_limit_buckets} table, so every instance counts together and a restart
 * changes nothing (KAN-294).
 *
 * <p>Each use locks the bucket's row in a short transaction of its own, on a connection of its own.
 * What was taken therefore stays taken when the caller's transaction rolls back, as it does in
 * memory. Rows are keyed by a hash, so the table names no restaurant, person or address.
 */
@Component
public class DatabaseBuckets implements RateLimitBuckets {

  private static final int CLEANUP_BATCH = 1_000;

  private final PostgreSQLSelectForUpdateBasedProxyManager<String> buckets;

  /**
   * Creates the store.
   *
   * @param dataSource the application's database
   */
  public DatabaseBuckets(DataSource dataSource) {
    this.buckets =
        Bucket4jPostgreSQL.selectForUpdateBasedBuilder(dataSource)
            .primaryKeyMapper(PrimaryKeyMapper.STRING)
            .table("rate_limit_buckets")
            // A bucket that is full again says nothing, so its row can go then.
            .expirationAfterWrite(
                ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(Duration.ZERO))
            .build();
  }

  /**
   * {@inheritDoc}
   *
   * <p>The limit is part of the row's key: a stored bucket keeps the limit it was made with, so a
   * changed setting starts new buckets instead of being ignored until the old ones expire.
   */
  @Override
  public Bucket bucket(String key, Bandwidth limit) {
    String row = "%s|%d|%d".formatted(key, limit.getCapacity(), limit.getRefillPeriodNanos());
    return buckets.getProxy(
        OpaqueTokens.hash(row), () -> BucketConfiguration.builder().addLimit(limit).build());
  }

  /**
   * Removes the rows of buckets that are full again.
   *
   * @return how many were removed
   */
  int removeExpired() {
    int total = 0;
    int removed;
    do {
      removed = buckets.removeExpired(CLEANUP_BATCH);
      total += removed;
    } while (removed == CLEANUP_BATCH);
    return total;
  }
}

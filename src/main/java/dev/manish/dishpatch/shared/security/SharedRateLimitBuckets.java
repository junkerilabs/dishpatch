package dev.manish.dishpatch.shared.security;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Token buckets for the global and authenticated rate limits, kept in PostgreSQL so every instance
 * counts the same requests (KAN-252). The per-endpoint policies stay in memory; the shared global
 * cap bounds the aggregate however many instances run.
 *
 * <p>One statement refills and spends a token atomically: concurrent requests on any instance
 * serialize on the bucket row, so the limit holds exactly. Token counts are exact decimals ({@code
 * numeric(12, 6)}), bound as {@link BigDecimal}, so no binary floating point reaches the schema.
 * Values are bound parameters; the upsert syntax is PostgreSQL's, the only database this
 * application runs on.
 *
 * <p>This hand-written store is interim: ADR 0016's follow-up is Bucket4j's JDBC/PostgreSQL proxy
 * manager ({@code bucket4j_jdk17-postgresql}), which needs that dependency fetched before it can
 * replace this class and its table.
 */
final class SharedRateLimitBuckets implements RateLimitFilter.BucketStore {

  private final JdbcClient jdbc;

  /**
   * Creates the store.
   *
   * @param jdbc the application's JDBC client
   */
  SharedRateLimitBuckets(JdbcClient jdbc) {
    this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
  }

  @Override
  public long tryConsume(String key, int capacity, Duration period, Instant now) {
    BigDecimal capacityTokens = BigDecimal.valueOf(capacity);
    BigDecimal refillPerSecond =
        capacityTokens.divide(BigDecimal.valueOf(period.toSeconds()), 6, RoundingMode.HALF_UP);
    List<BigDecimal> remaining =
        jdbc.sql(
                """
                INSERT INTO rate_limit_buckets (bucket_key, tokens, updated_at)
                VALUES (:key, :capacity - 1, :now)
                ON CONFLICT (bucket_key) DO UPDATE SET
                    tokens = LEAST(
                        :capacity,
                        rate_limit_buckets.tokens
                            + EXTRACT(EPOCH FROM (:now - rate_limit_buckets.updated_at))
                                * :refillPerSecond) - 1,
                    updated_at = :now
                WHERE LEAST(
                        :capacity,
                        rate_limit_buckets.tokens
                            + EXTRACT(EPOCH FROM (:now - rate_limit_buckets.updated_at))
                                * :refillPerSecond) >= 1
                RETURNING tokens
                """)
            .param("key", key)
            .param("capacity", capacityTokens)
            .param("refillPerSecond", refillPerSecond)
            .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
            .query(BigDecimal.class)
            .list();
    if (!remaining.isEmpty()) {
      return 0;
    }
    // Empty bucket: one token refills after period/capacity.
    return Math.max(1, period.toSeconds() / capacity);
  }
}

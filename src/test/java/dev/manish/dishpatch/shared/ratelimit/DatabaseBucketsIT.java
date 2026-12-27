package dev.manish.dishpatch.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import io.github.bucket4j.Bandwidth;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Buckets in PostgreSQL. A store of its own stands for another instance, or for a restarted one.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class DatabaseBucketsIT {

  private static final Bandwidth TWO_A_DAY =
      Bandwidth.builder().capacity(2).refillIntervally(2, Duration.ofDays(1)).build();

  @Autowired private DatabaseBuckets buckets;
  @Autowired private DataSource dataSource;
  @Autowired private TransactionTemplate transactions;

  private final String key = "test|" + UUID.randomUUID();

  @Test
  void limitSpentThroughOneInstance_isSpentOnTheOther_andAfterRestart() {
    DatabaseBuckets other = new DatabaseBuckets(dataSource);

    assertThat(buckets.bucket(key, TWO_A_DAY).tryConsume(1)).isTrue();
    assertThat(other.bucket(key, TWO_A_DAY).tryConsume(1)).isTrue();

    assertThat(buckets.bucket(key, TWO_A_DAY).tryConsume(1)).isFalse();
    assertThat(other.bucket(key, TWO_A_DAY).tryConsume(1)).isFalse();
    assertThat(new DatabaseBuckets(dataSource).bucket(key, TWO_A_DAY).tryConsume(1)).isFalse();
  }

  @Test
  void tokenGivenBack_canBeTakenAgain() {
    buckets.bucket(key, TWO_A_DAY).tryConsume(2);

    buckets.bucket(key, TWO_A_DAY).addTokens(1);

    assertThat(buckets.bucket(key, TWO_A_DAY).getAvailableTokens()).isEqualTo(1);
  }

  @Test
  void tokenTakenInRolledBackTransaction_staysTaken() {
    transactions.executeWithoutResult(status -> {
      buckets.bucket(key, TWO_A_DAY).tryConsume(1);
      status.setRollbackOnly();
    });

    assertThat(buckets.bucket(key, TWO_A_DAY).getAvailableTokens()).isEqualTo(1);
  }

  @Test
  void changedLimit_countsAtOnce() {
    buckets.bucket(key, TWO_A_DAY).tryConsume(2);

    assertThat(
            buckets
                .bucket(key, RateLimitBuckets.evenly(5, Duration.ofDays(1)))
                .getAvailableTokens())
        .isEqualTo(5);
  }

  @Test
  void rows_doNotNameWhatIsCounted() {
    String address = TestData.ipv4();
    buckets.bucket("test|ip:%s".formatted(address), TWO_A_DAY).tryConsume(1);

    assertThat(
            JdbcClient.create(dataSource)
                .sql("SELECT id FROM rate_limit_buckets")
                .query(String.class)
                .list())
        .isNotEmpty()
        .allSatisfy(id -> assertThat(id).matches("[0-9a-f]{64}"));
  }

  @Test
  void cleanup_removesFullBuckets_andKeepsSpentOnes() {
    buckets.bucket(key, RateLimitBuckets.evenly(1, Duration.ofMillis(1))).tryConsume(1);
    buckets.bucket(key, TWO_A_DAY).tryConsume(2);
    await().until(() -> fullBuckets() > 0);

    buckets.removeExpired();

    assertThat(fullBuckets()).isZero();
    assertThat(buckets.bucket(key, TWO_A_DAY).tryConsume(1)).isFalse();
  }

  /** How many rows a cleanup should take. */
  private long fullBuckets() {
    return JdbcClient.create(dataSource)
        .sql("SELECT count(*) FROM rate_limit_buckets WHERE expires_at < :now")
        .param("now", System.currentTimeMillis())
        .query(Long.class)
        .single();
  }
}

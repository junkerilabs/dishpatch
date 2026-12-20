package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "DATABASE_POOL_MAX_SIZE=2",
      "DATABASE_POOL_ACQUIRE_TIMEOUT_MS=250",
      "DATABASE_STATEMENT_TIMEOUT=1s",
      "DATABASE_LOCK_TIMEOUT=200ms",
      "DATABASE_SLOW_QUERY_THRESHOLD=100ms"
    })
@Import(PostgresContainerConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class DatabaseConnectionIT {

  private static final String QUERY_CANCELED = "57014";
  private static final String LOCK_NOT_AVAILABLE = "55P03";

  @Autowired private DataSource dataSource;
  @Autowired private JdbcClient jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ApplicationContext context;

  @Test
  void pool_usesConfiguredSizeAndAcquireTimeout() throws SQLException {
    HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);

    assertThat(pool.getMaximumPoolSize()).isEqualTo(2);
    assertThat(pool.getConnectionTimeout()).isEqualTo(250);
  }

  @Test
  void exhaustedPool_failsAfterAcquireTimeoutInsteadOfQueueing() throws SQLException {
    try (Connection first = dataSource.getConnection();
        Connection second = dataSource.getConnection()) {
      long start = System.nanoTime();

      assertThatExceptionOfType(SQLTransientConnectionException.class)
          .isThrownBy(dataSource::getConnection);

      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
      assertThat(first.isValid(1)).isTrue();
      assertThat(second.isValid(1)).isTrue();
    }
  }

  @Test
  void connections_carryConfiguredStatementAndLockTimeouts() {
    assertThat(jdbc.sql("show statement_timeout").query(String.class).single()).isEqualTo("1s");
    assertThat(jdbc.sql("show lock_timeout").query(String.class).single()).isEqualTo("200ms");
  }

  @Test
  void statementLongerThanTimeout_isCancelled() throws SQLException {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {

      assertThatExceptionOfType(SQLException.class)
          .isThrownBy(() -> statement.execute("select pg_sleep(5)"))
          .extracting(SQLException::getSQLState)
          .isEqualTo(QUERY_CANCELED);
    }
  }

  @Test
  void lockHeldByAnotherConnection_failsAfterLockTimeout() throws SQLException {
    try (Connection holder = dataSource.getConnection();
        Connection waiter = dataSource.getConnection();
        Statement holding = holder.createStatement();
        Statement waiting = waiter.createStatement()) {
      holder.setAutoCommit(false);
      waiter.setAutoCommit(false);
      try {
        holding.execute("select pg_advisory_xact_lock(4242)");

        assertThatExceptionOfType(SQLException.class)
            .isThrownBy(() -> waiting.execute("select pg_advisory_xact_lock(4242)"))
            .extracting(SQLException::getSQLState)
            .isEqualTo(LOCK_NOT_AVAILABLE);
      } finally {
        holder.rollback();
        waiter.rollback();
      }
    }
  }

  @Test
  void slowStatement_isLoggedWithDurationButWithoutParameterValues(CapturedOutput output) {
    String marker = TestData.secret("", 32);
    Integer result =
        jdbc.sql("select 1 from pg_sleep(0.2) where :marker is not null")
            .param("marker", marker)
            .query(Integer.class)
            .single();

    assertThat(result).isEqualTo(1);
    assertThat(output)
        .contains("Slow query: ")
        .contains("ms, succeeded")
        .contains("pg_sleep(0.2)")
        .doesNotContain(marker);
  }

  @Test
  void readOnlyTransaction_rejectsWrites() {
    TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
    readOnly.setReadOnly(true);

    assertThatThrownBy(() ->
            readOnly.executeWithoutResult(
                status -> jdbc.sql("create temporary table read_only_probe (id integer)").update()))
        .hasStackTraceContaining("read-only transaction");
  }

  @Test
  void openSessionInView_isDisabled() {
    assertThat(context.getBeanNamesForType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
  }
}

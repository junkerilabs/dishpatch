package dev.manish.dishpatch.shared.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.manish.dishpatch.shared.persistence.DatabaseProperties.Replica;
import dev.manish.dishpatch.shared.tenancy.TenantDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The read replica that reports and exports use (KAN-184): a second connection pool, and whether
 * the replica is close enough behind the primary to be used now.
 *
 * <p>The replica is a physical standby of the primary, so it has the same logins; the pool copies
 * the primary's login and timeouts. A replica that is down, too far behind or not a standby is
 * never an error: reports read the primary until a check finds it fit again.
 */
class ReadReplica implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(ReadReplica.class);

  /** Seconds a check waits for the replica's answer. */
  private static final String CHECK_TIMEOUT_SECONDS = "5";

  private static final String PRIMARY_POSITION = "SELECT CAST(pg_current_wal_lsn() AS text)";

  /**
   * Zero once the replica has replayed everything the primary had written when asked, otherwise the
   * age of the last transaction it replayed. That age alone would grow whenever nobody writes. On a
   * server that is not a standby it is null, and must stay null: GREATEST, which would keep clock
   * differences from making it negative, would also turn null into zero. These functions exist only
   * in PostgreSQL.
   */
  private static final String REPLICA_LAG_SECONDS =
      """
      SELECT CASE WHEN pg_last_wal_replay_lsn() >= CAST(:position AS pg_lsn) THEN 0
                  ELSE EXTRACT(EPOCH FROM now() - pg_last_xact_replay_timestamp())
             END
      """;

  private final Replica settings;
  private final HikariDataSource pool;
  private final TenantDataSource reports;
  private final JdbcClient primary;
  private final JdbcClient replica;

  /** The lag at the last check, or {@code null} when that check could not tell. */
  private volatile Duration lag;

  /**
   * Creates the pool, which connects only when it is first used, so a replica that is down does not
   * stop the application from starting.
   *
   * @param primary the primary's pool, whose login and timeouts the replica's pool copies
   * @param settings where the replica is and how far behind it may be
   */
  ReadReplica(HikariDataSource primary, Replica settings) {
    this.settings = settings;
    HikariConfig config = new HikariConfig();
    primary.copyStateTo(config);
    config.setPoolName("%s-replica".formatted(primary.getPoolName()));
    config.setJdbcUrl(settings.url());
    config.setMaximumPoolSize(settings.poolMaxSize());
    config.setMinimumIdle(0);
    config.setReadOnly(true);
    config.setInitializationFailTimeout(-1);
    config.setMetricsTrackerFactory(null);
    this.pool = new HikariDataSource(config);
    this.reports = new TenantDataSource(pool);
    this.primary = JdbcClient.create(primary);
    this.replica = JdbcClient.create(checkConnections(settings, primary));
  }

  /** Checks connect on their own, so reports that fill the pool don't look like a dead replica. */
  private static DriverManagerDataSource checkConnections(
      Replica settings, HikariDataSource primary) {
    Properties timeouts = new Properties();
    timeouts.setProperty("connectTimeout", CHECK_TIMEOUT_SECONDS);
    timeouts.setProperty("socketTimeout", CHECK_TIMEOUT_SECONDS);
    DriverManagerDataSource connections =
        new DriverManagerDataSource(settings.url(), primary.getUsername(), primary.getPassword());
    connections.setConnectionProperties(timeouts);
    return connections;
  }

  /** Measures the lag. Every instance checks for itself, so this is not a db-scheduler job. */
  @Scheduled(fixedDelayString = "${dishpatch.database.replica.check-interval}")
  void check() {
    boolean wasUsable = isUsable();
    try {
      String position = primary.sql(PRIMARY_POSITION).query(String.class).single();
      Double seconds =
          replica
              .sql(REPLICA_LAG_SECONDS)
              .param("position", position)
              .query(Double.class)
              .optional()
              .orElse(null);
      lag = seconds == null ? null : Duration.ofMillis(Math.max(0, Math.round(seconds * 1000)));
    } catch (DataAccessException error) {
      lag = null;
      LOG.atDebug().setMessage("Read replica check failed").setCause(error).log();
    }
    if (wasUsable != isUsable()) {
      LOG.atWarn()
          .setMessage(
              isUsable()
                  ? "Read replica is keeping up; reports read from it"
                  : "Read replica is unavailable or too far behind; reports read the primary")
          .addKeyValue("lagMs", lag == null ? null : lag.toMillis())
          .log();
    }
  }

  /**
   * How far behind the primary the replica was at the last check.
   *
   * @return the lag, or empty when it is unknown: not checked yet, unreachable or not a standby
   */
  Optional<Duration> lag() {
    return Optional.ofNullable(lag);
  }

  /**
   * Whether reports may read from the replica now.
   *
   * @return true when its last known lag is within the limit
   */
  boolean isUsable() {
    Duration current = lag;
    return current != null && current.compareTo(settings.maxLag()) <= 0;
  }

  /**
   * A connection for a report, while the replica is usable.
   *
   * @return the connection, or empty when the report should read the primary
   * @throws SQLException when reports already hold every replica connection; they wait for each
   *     other rather than spill onto the primary, which checkout needs
   */
  Optional<Connection> connection() throws SQLException {
    if (!isUsable()) {
      return Optional.empty();
    }
    try {
      return Optional.of(reports.getConnection());
    } catch (SQLException error) {
      if (pool.getHikariPoolMXBean().getActiveConnections() >= pool.getMaximumPoolSize()) {
        throw error;
      }
      lag = null;
      LOG.atWarn()
          .setMessage("Read replica refused a connection; reports read the primary")
          .setCause(error)
          .log();
      return Optional.empty();
    }
  }

  HikariDataSource pool() {
    return pool;
  }

  @Override
  public void close() {
    pool.close();
  }
}

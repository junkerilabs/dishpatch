package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zaxxer.hikari.HikariDataSource;
import dev.manish.dishpatch.shared.persistence.DatabaseProperties.Replica;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** The application with a real primary and a streaming standby of it (KAN-184). */
@Testcontainers
@SpringBootTest(
    properties = {
      "DATABASE_POOL_ACQUIRE_TIMEOUT_MS=500",
      "DATABASE_REPLICA_MAX_LAG=1s",
      "DATABASE_REPLICA_CHECK_INTERVAL=100ms"
    })
@AutoConfigureMockMvc
class ReadReplicaIT {

  private static final Duration SOON = Duration.ofSeconds(30);
  private static final String APP_LOGIN = "dishpatch_app";
  private static final String APP_PASSWORD = TestData.password();
  private static final Network NETWORK = Network.newNetwork();

  // The image only lets clients in; a standby needs its own line.
  private static final String ALLOW_REPLICATION =
      "echo 'host replication all all scram-sha-256' >> \"$PGDATA/pg_hba.conf\"\n";

  @Container
  private static final PostgreSQLContainer PRIMARY =
      new PostgreSQLContainer(PostgresContainerConfiguration.POSTGIS_IMAGE)
          .withNetwork(NETWORK)
          .withNetworkAliases("primary")
          .withEnv("APP_DB_USERNAME", APP_LOGIN)
          .withEnv("APP_DB_PASSWORD", APP_PASSWORD)
          .withCopyFileToContainer(
              MountableFile.forHostPath("deploy/postgres/create-runtime-login.sh"),
              "/docker-entrypoint-initdb.d/10-create-runtime-login.sh")
          .withCopyToContainer(
              Transferable.of(ALLOW_REPLICATION),
              "/docker-entrypoint-initdb.d/20-allow-replication.sh");

  @Container
  private static final GenericContainer<?> STANDBY =
      new GenericContainer<>(PostgresContainerConfiguration.POSTGIS_IMAGE)
          .dependsOn(PRIMARY)
          .withNetwork(NETWORK)
          .withExposedPorts(5432)
          .withEnv("PGPASSWORD", PRIMARY.getPassword())
          .withEnv("PGDATA", "/tmp/standby")
          .withCreateContainerCmdModifier(command ->
              command
                  .withUser("postgres")
                  .withEntrypoint(
                      "sh",
                      "-c",
                      "pg_basebackup -h primary -U %s -D \"$PGDATA\" -R -X stream && exec postgres"
                          .formatted(PRIMARY.getUsername())))
          .waitingFor(
              Wait.forLogMessage(".*database system is ready to accept read-only.*", 1)
                  .withStartupTimeout(Duration.ofMinutes(2)));

  @Autowired private Probe probe;
  @Autowired private DataSource dataSource;
  @Autowired private ReadReplica replica;
  @Autowired private MeterRegistry meters;
  @Autowired private MockMvc mvc;

  @DynamicPropertySource
  static void databases(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", PRIMARY::getJdbcUrl);
    registry.add("spring.datasource.username", () -> APP_LOGIN);
    registry.add("spring.datasource.password", () -> APP_PASSWORD);
    // Named here too, or a run against an external database would migrate that one instead.
    registry.add("spring.flyway.url", PRIMARY::getJdbcUrl);
    registry.add("spring.flyway.user", PRIMARY::getUsername);
    registry.add("spring.flyway.password", PRIMARY::getPassword);
    registry.add("DATABASE_REPLICA_URL", ReadReplicaIT::standbyUrl);
  }

  private static String standbyUrl() {
    return "jdbc:postgresql://%s:%d/%s"
        .formatted(STANDBY.getHost(), STANDBY.getMappedPort(5432), PRIMARY.getDatabaseName());
  }

  private static JdbcClient owner(String url) {
    return JdbcClient.create(
        new DriverManagerDataSource(url, PRIMARY.getUsername(), PRIMARY.getPassword()));
  }

  @BeforeEach
  void replicaKeepsUp() {
    await().atMost(SOON).until(replica::isUsable);
  }

  @Test
  void report_readsTheReplica() {
    assertThat(probe.reportReadsStandby()).isTrue();
  }

  @Test
  void otherReadOnlyTransaction_readsThePrimary() {
    assertThat(probe.ordinaryReadReadsStandby()).isFalse();
  }

  @Test
  void write_landsOnThePrimaryAndReachesTheReplicaOnlyByReplication() {
    String slug = "replica-" + UUID.randomUUID();

    assertThat(probe.write(slug)).isFalse();

    await().atMost(SOON).until(() -> tenantsNamed(owner(standbyUrl()), slug) == 1);
  }

  @Test
  void reportJoiningWrite_staysOnThePrimary() {
    assertThat(probe.writeThenReport("replica-" + UUID.randomUUID())).isFalse();
  }

  @Test
  void writeInsideReport_isRefused() {
    String slug = "replica-" + UUID.randomUUID();

    assertThatThrownBy(() -> probe.reportThatWrites(slug))
        .hasStackTraceContaining("read-only transaction");
    assertThat(tenantsNamed(owner(PRIMARY.getJdbcUrl()), slug)).isZero();
  }

  @Test
  void replicaTooFarBehind_sendsReportsToThePrimaryUntilItCatchesUp() throws Exception {
    JdbcClient standby = owner(standbyUrl());
    standby.sql("select pg_wal_replay_pause()").query().singleRow();
    try {
      probe.write("replica-" + UUID.randomUUID());
      await().atMost(SOON).until(() -> !replica.isUsable());

      assertThat(probe.reportReadsStandby()).isFalse();
      assertThat(replica.lag()).hasValueSatisfying(lag -> assertThat(lag).isPositive());
      assertThat(usableGauge()).isZero();
      // Reports still work, so the application is not down.
      mvc.perform(get("/actuator/health"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("UP"));
    } finally {
      standby.sql("select pg_wal_replay_resume()").query().singleRow();
    }
    await().atMost(SOON).until(replica::isUsable);

    assertThat(probe.reportReadsStandby()).isTrue();
    assertThat(usableGauge()).isEqualTo(1);
    assertThat(meters.get("dishpatch.database.replica.lag").timeGauge().value()).isNotNaN();
  }

  @Test
  void serverThatIsNoStandbyOrDoesNotAnswer_isNeverUsed() throws SQLException {
    for (String url : new String[] {PRIMARY.getJdbcUrl(), "jdbc:postgresql://127.0.0.1:1/none"}) {
      try (ReadReplica other = replicaAt(url, 1)) {
        other.check();

        assertThat(other.lag()).isEmpty();
        assertThat(other.connection()).isEmpty();
      }
    }
  }

  @Test
  void reportsHoldingEveryConnection_makeTheNextOneFailRatherThanUseThePrimary()
      throws SQLException {
    try (ReadReplica small = replicaAt(standbyUrl(), 1)) {
      small.check();
      try (Connection held = small.connection().orElseThrow()) {
        assertThat(held.isReadOnly()).isTrue();
        assertThatExceptionOfType(SQLTransientConnectionException.class)
            .isThrownBy(small::connection);
      }
    }
  }

  @Test
  void replicaRefusingConnections_sendsReportsToThePrimaryAtOnce() throws SQLException {
    JdbcClient primary = owner(PRIMARY.getJdbcUrl());
    try (ReadReplica other = replicaAt(standbyUrl(), 1)) {
      other.check();
      primary.sql("alter role dishpatch_app nologin").update();
      await()
          .atMost(SOON)
          .until(() ->
              !owner(standbyUrl())
                  .sql("select rolcanlogin from pg_roles where rolname = 'dishpatch_app'")
                  .query(Boolean.class)
                  .single());

      assertThat(other.connection()).isEmpty();
      assertThat(other.isUsable()).isFalse();
    } finally {
      primary.sql("alter role dishpatch_app login").update();
    }
  }

  private ReadReplica replicaAt(String url, int poolSize) throws SQLException {
    return new ReadReplica(
        dataSource.unwrap(HikariDataSource.class),
        new Replica(url, poolSize, Duration.ofSeconds(30), Duration.ofSeconds(10)));
  }

  private double usableGauge() {
    return meters.get("dishpatch.database.replica.usable").gauge().value();
  }

  private static int tenantsNamed(JdbcClient jdbc, String slug) {
    return jdbc.sql("select count(*) from tenants where slug = :slug")
        .param("slug", slug)
        .query(Integer.class)
        .single();
  }

  @TestConfiguration(proxyBeanMethods = false)
  @Import(ProbeWrites.class)
  static class Probes {

    @Bean
    Probe probe(JdbcClient jdbc, ProbeWrites writes) {
      return new Probe(jdbc, writes);
    }
  }

  /** Says which server a transaction runs on. */
  static class Probe {

    private final JdbcClient jdbc;
    private final ProbeWrites writes;

    Probe(JdbcClient jdbc, ProbeWrites writes) {
      this.jdbc = jdbc;
      this.writes = writes;
    }

    @ReportTransaction
    public boolean reportReadsStandby() {
      return onStandby();
    }

    @Transactional(readOnly = true)
    public boolean ordinaryReadReadsStandby() {
      return onStandby();
    }

    @Transactional
    public boolean write(String slug) {
      writes.insert(slug);
      return onStandby();
    }

    @Transactional
    public boolean writeThenReport(String slug) {
      writes.insert(slug);
      return writes.reportReadsStandby();
    }

    @ReportTransaction
    public void reportThatWrites(String slug) {
      writes.insert(slug);
    }

    private boolean onStandby() {
      return jdbc.sql("select pg_is_in_recovery()").query(Boolean.class).single();
    }
  }

  /** A second bean, so its calls pass through the transaction proxy. */
  static class ProbeWrites {

    private final JdbcClient jdbc;

    ProbeWrites(JdbcClient jdbc) {
      this.jdbc = jdbc;
    }

    void insert(String slug) {
      jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, :slug)")
          .param("id", UUID.randomUUID())
          .param("slug", slug)
          .update();
    }

    @ReportTransaction
    public boolean reportReadsStandby() {
      return jdbc.sql("select pg_is_in_recovery()").query(Boolean.class).single();
    }
  }
}

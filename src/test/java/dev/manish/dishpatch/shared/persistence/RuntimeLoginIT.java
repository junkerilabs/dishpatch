package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The application connects as its own login, which reads and writes rows and changes nothing else
 * (KAN-209). Everything here runs through the application's data source, except the last check,
 * which connects as the schema owner to show the audit triggers still guard the log.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class RuntimeLoginIT {

  @Autowired private JdbcClient jdbc;

  @Autowired private FlywayConnectionDetails schemaOwner;
  @Autowired private ObjectProvider<PostgreSQLContainer> container;
  @Autowired private JdbcConnectionDetails applicationLogin;

  private UUID tenantId;

  @BeforeEach
  void addTenantWithOneAuditEvent() {
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, "rl-" + tenantId, "Runtime login")
        .update();
    jdbc.sql(
            "insert into audit_events (id, tenant_id, action, outcome) values (?, ?, 'TEST_EVENT',"
                + " 'SUCCESS')")
        .params(UUID.randomUUID(), tenantId)
        .update();
  }

  @Test
  void application_connectsAsTheRuntimeLogin() {
    assertThat(jdbc.sql("select current_user").query(String.class).single())
        .isEqualTo(applicationLogin.getUsername())
        .isNotEqualTo(schemaOwner.getUsername());
  }

  // Tables an extension owns, such as PostGIS's spatial_ref_sys, are left out: the migrations don't
  // create them, and on hosted servers like Neon they belong to the provider's admin role, so V24's
  // grants can't reach them. runtimeLogin_readsPostgisReferenceSystems covers what the app needs.
  @Test
  void runtimeLogin_readsAndWritesEveryTableButTheProtectedOnes() {
    List<String> missing =
        jdbc.sql(
                """
                select c.relname
                  from pg_class c
                  join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname = 'public'
                   and c.relkind in ('r', 'p')
                   and c.relname not in ('audit_events', 'platform_audit_events',
                                         'flyway_schema_history', 'tenants',
                                         'platform_operators', 'orders', 'order_items',
                                         'order_status_history', 'payments', 'refunds',
                                         'refund_items', 'loyalty_ledger_entries', 'print_jobs')
                   and not exists (select 1 from pg_depend d
                                    where d.classid = 'pg_class'::regclass
                                      and d.objid = c.oid
                                      and d.deptype = 'e')
                   and not (has_table_privilege(c.oid, 'SELECT')
                            and has_table_privilege(c.oid, 'INSERT')
                            and has_table_privilege(c.oid, 'UPDATE')
                            and has_table_privilege(c.oid, 'DELETE'))
                """)
            .query(String.class)
            .list();

    assertThat(missing).isEmpty();
  }

  /** Coordinate conversions look up spatial reference systems in PostGIS's own table. */
  @Test
  void runtimeLogin_readsPostgisReferenceSystems() {
    assertThat(
            jdbc.sql("select count(*) from spatial_ref_sys where srid = 4326")
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void runtimeLogin_canAddAndReadAuditEventsButNeverChangeThem() {
    assertThat(
            jdbc.sql("select count(*) from audit_events where tenant_id = ?")
                .param(tenantId)
                .query(Long.class)
                .single())
        .isEqualTo(1L);

    assertThatThrownBy(() ->
            jdbc.sql("update audit_events set action = 'NOTHING' where tenant_id = ?")
                .param(tenantId)
                .update())
        .hasMessageContaining("permission denied for table audit_events");
    assertThatThrownBy(
            () -> jdbc.sql("delete from audit_events where tenant_id = ?").param(tenantId).update())
        .hasMessageContaining("permission denied for table audit_events");
    assertThatThrownBy(() -> jdbc.sql("truncate audit_events").update())
        .hasMessageContaining("permission denied for table audit_events");
  }

  /** KAN-288: financial, history and operator rows cannot be erased by the runtime login. */
  @Test
  void runtimeLogin_cannotDeleteProtectedRows() {
    for (String table :
        new String[] {
          "tenants", "platform_operators", "orders", "payments", "refunds", "print_jobs"
        }) {
      assertThatThrownBy(() -> jdbc.sql("delete from " + table).update())
          .as(table)
          .hasMessageContaining("permission denied for table " + table);
    }
    assertThatThrownBy(() -> jdbc.sql("update platform_audit_events set action = 'X'").update())
        .hasMessageContaining("permission denied for table platform_audit_events");
    assertThatThrownBy(() -> jdbc.sql("delete from platform_audit_events").update())
        .hasMessageContaining("permission denied for table platform_audit_events");
  }

  @Test
  void runtimeLogin_cannotChangeTheSchema() {
    assertThatThrownBy(() -> jdbc.sql("create table intruder (id int)").update())
        .hasMessageContaining("permission denied for schema public");
    assertThatThrownBy(() -> jdbc.sql("alter table tenants add column intruder int").update())
        .hasMessageContaining("must be owner of");
    assertThatThrownBy(
            () -> jdbc.sql("drop trigger trg_audit_events_append_only on audit_events").update())
        .hasMessageContaining("must be owner of");
    assertThatThrownBy(() -> jdbc.sql("drop table audit_events").update())
        .hasMessageContaining("must be owner of");
  }

  @Test
  void runtimeLogin_canReadButNotRewriteTheMigrationHistory() {
    assertThat(jdbc.sql("select count(*) from flyway_schema_history").query(Long.class).single())
        .isPositive();

    assertThatThrownBy(() -> jdbc.sql("delete from flyway_schema_history").update())
        .hasMessageContaining("permission denied for table flyway_schema_history");
  }

  @Test
  void schemaOwner_isStillStoppedByTheAuditTriggers() throws Exception {
    try (Connection owner =
            DriverManager.getConnection(
                schemaOwner.getJdbcUrl(), schemaOwner.getUsername(), schemaOwner.getPassword());
        PreparedStatement update =
            owner.prepareStatement(
                "update audit_events set action = 'NOTHING' where tenant_id = ?")) {
      update.setObject(1, tenantId);

      assertThatThrownBy(update::executeUpdate).hasMessageContaining("append-only");
    }
  }

  @Test
  void loginScript_refusesToResetTheSchemaOwner() throws Exception {
    // The script runs inside the PostgreSQL image, so this needs the test container. A run
    // against an external database, such as the Aiven workflow's, has none.
    PostgreSQLContainer postgres = container.getIfAvailable();
    assumeTrue(postgres != null, "runs the login script inside the test container");
    var result =
        postgres.execInContainer(
            "sh",
            "-c",
            "APP_DB_USERNAME=\"$POSTGRES_USER\" APP_DB_PASSWORD=unused sh"
                + " sh /docker-entrypoint-initdb.d/10-create-runtime-login.sh");

    assertThat(result.getExitCode()).isEqualTo(1);
    assertThat(result.getStderr()).contains("must differ from POSTGRES_USER");
  }

  @Test
  void loginScript_stripsPreExistingRoleAttributes() throws Exception {
    PostgreSQLContainer postgres = container.getIfAvailable();
    assumeTrue(postgres != null, "runs the login script inside the test container");
    String role = "runtime_strip_test";
    try (Connection owner =
            DriverManager.getConnection(
                schemaOwner.getJdbcUrl(), schemaOwner.getUsername(), schemaOwner.getPassword());
        PreparedStatement create =
            owner.prepareStatement(
                "create role " + role + " login createdb createrole replication bypassrls")) {
      create.executeUpdate();
    }
    try {
      var result =
          postgres.execInContainer(
              "sh",
              "-c",
              "APP_DB_USERNAME="
                  + role
                  + " APP_DB_PASSWORD=strip-test-password"
                  + " sh /docker-entrypoint-initdb.d/10-create-runtime-login.sh");
      assertThat(result.getExitCode()).isZero();

      Boolean powerful =
          jdbc.sql(
                  "select rolsuper or rolcreatedb or rolcreaterole or rolreplication"
                      + " or rolbypassrls from pg_roles where rolname = ?")
              .param(role)
              .query(Boolean.class)
              .single();
      assertThat(powerful).isFalse();
    } finally {
      try (Connection owner =
              DriverManager.getConnection(
                  schemaOwner.getJdbcUrl(), schemaOwner.getUsername(), schemaOwner.getPassword());
          PreparedStatement drop = owner.prepareStatement("drop role if exists " + role)) {
        drop.executeUpdate();
      }
    }
  }
}

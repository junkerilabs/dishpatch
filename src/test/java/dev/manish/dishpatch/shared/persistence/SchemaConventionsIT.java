package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checks every table that the migrations create against the database conventions in ADR 0011, so a
 * new migration that breaks one fails the build instead of waiting for review.
 *
 * <p>Each query returns the offending objects; an empty list means the rule holds.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class SchemaConventionsIT {

  /**
   * Tables whose layout a tool dictates rather than our conventions: Flyway's history, PostGIS's
   * reference systems, db-scheduler's task table (V40, ADR 0013) and Bucket4j's buckets (KAN-294).
   */
  private static final String OWN_TABLES =
      """
      select c.oid, c.relname
        from pg_class c
        join pg_namespace n on n.oid = c.relnamespace
       where n.nspname = 'public'
         and c.relkind in ('r', 'p')
         and c.relname not in ('flyway_schema_history', 'spatial_ref_sys', 'scheduled_tasks',
                               'rate_limit_buckets')
      """;

  /**
   * Tables that belong to no tenant. Every other table must carry {@code tenant_id}, so adding a
   * table here is a reviewed decision rather than something a migration can do by leaving the
   * column out. Plans are the platform's offer to every tenant (KAN-162). A global table may still
   * name a tenant on some rows, such as a processing rate agreed for one location; its {@code
   * tenant_id} is then optional but still a foreign key with a leading index. Unrouted Stripe
   * events name no connected account Dishpatch knows, so they have no tenant yet (KAN-217). An
   * outside program registers before anyone of any restaurant lets it in (KAN-372).
   */
  private static final String GLOBAL_TABLES =
      """
      ('tenants', 'plans', 'platform_operators', 'operator_refresh_tokens', \
      'platform_audit_events', 'platform_fee_tiers', 'processing_rates', 'extra_offers',
      'operator_totp_enrolments', 'operator_recovery_codes', 'stripe_unrouted_events',
      'location_categories', 'operator_password_steps', 'outside_programs')\
      """;

  /**
   * Foreign keys between two tenant-owned tables that do not carry {@code tenant_id} across, as
   * {@code (tenant_id, x_id) references x (tenant_id, id)}. With the tenant in the key the database
   * refuses a row that points at another tenant's row, whatever the application does.
   */
  private static final String SINGLE_TENANT_REFERENCES =
      """
      select own.relname || ': ' || k.conname || ' must reference (tenant_id, id)'
        from own
        join pg_constraint k
          on k.conrelid = own.oid and k.contype = 'f' and k.confrelid <> 'tenants'::regclass
        join pg_attribute a
          on a.attrelid = own.oid and a.attname = 'tenant_id' and not a.attisdropped
        join pg_attribute b
          on b.attrelid = k.confrelid and b.attname = 'tenant_id' and not b.attisdropped
       where not exists (
             select 1
               from unnest(k.conkey, k.confkey) as pair(own_column, referenced_column)
              where pair.own_column = a.attnum and pair.referenced_column = b.attnum)
      """;

  /** {@code pg_trigger.tgtype} bits for a row-level trigger that fires before an update. */
  private static final int ROW_BEFORE_UPDATE = 1 | 2 | 16;

  @Autowired private DataSource dataSource;
  @Autowired private FlywayConnectionDetails schemaOwner;

  private JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
  }

  @Test
  void migrations_createTheSharedTables() {
    List<String> tables =
        jdbc.sql("with own as (%s) select relname from own order by relname".formatted(OWN_TABLES))
            .query(String.class)
            .list();

    assertThat(tables).contains("tenants").doesNotContain("outbox_events");
  }

  @Test
  void everyTable_hasUuidPrimaryKeyNamedAfterTable() {
    List<String> violations =
        violations(
            """
            select own.relname
              from own
             where not exists (
                   select 1
                     from pg_constraint k
                     join pg_attribute a on a.attrelid = k.conrelid and a.attnum = k.conkey[1]
                    where k.conrelid = own.oid
                      and k.contype = 'p'
                      and k.conname = 'pk_' || own.relname
                      and cardinality(k.conkey) = 1
                      and a.attname = 'id'
                      and a.atttypid = 'uuid'::regtype)
            """);

    assertThat(violations).isEmpty();
  }

  @Test
  void everyTable_hasAuditTimestampsKeptByTrigger() {
    List<String> violations =
        violations(
            """
            select own.relname || '.' || required.column_name
              from own
             cross join (values ('created_at'), ('updated_at')) as required(column_name)
             where not exists (
                   select 1
                     from pg_attribute a
                    where a.attrelid = own.oid
                      and a.attname = required.column_name
                      and a.attnotnull
                      and a.atttypid = 'timestamptz'::regtype
                      and pg_get_expr(
                            (select d.adbin
                               from pg_attrdef d
                              where d.adrelid = a.attrelid and d.adnum = a.attnum),
                            a.attrelid) = 'now()')
            union all
            select own.relname || ' has no enabled BEFORE UPDATE FOR EACH ROW set_updated_at trigger'
              from own
             where not exists (
                   select 1
                     from pg_trigger t
                    where t.tgrelid = own.oid
                      and not t.tgisinternal
                      and t.tgenabled <> 'D'
                      and t.tgtype & %d = %d
                      and t.tgattr = ''::int2vector
                      and t.tgqual is null
                      and t.tgfoid = 'set_updated_at'::regproc)
            """
                .formatted(ROW_BEFORE_UPDATE, ROW_BEFORE_UPDATE));

    assertThat(violations).isEmpty();
  }

  @Test
  void schema_definesNoEnumTypes() {
    List<String> enums =
        jdbc.sql(
                """
                select t.typname
                  from pg_type t
                  join pg_namespace n on n.oid = t.typnamespace
                 where n.nspname = 'public' and t.typtype = 'e'
                """)
            .query(String.class)
            .list();

    assertThat(enums).isEmpty();
  }

  @Test
  void everyColumn_avoidsFloatingPointUnzonedTimesAndUnboundedNumeric() {
    List<String> violations =
        violations(
            """
            select own.relname || '.' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
              from own
              join pg_attribute a on a.attrelid = own.oid and a.attnum > 0 and not a.attisdropped
             where a.atttypid in ('real'::regtype, 'double precision'::regtype, 'money'::regtype,
                                  'timestamp'::regtype, 'timetz'::regtype, 'json'::regtype)
                or (a.atttypid = 'numeric'::regtype and a.atttypmod = -1)
            """);

    assertThat(violations).isEmpty();
  }

  @Test
  void everyConstraint_isNamedWithItsTypePrefix() {
    List<String> violations =
        violations(
            """
            select own.relname || ': ' || k.conname
              from own
              join pg_constraint k on k.conrelid = own.oid
             where (k.contype = 'p' and k.conname not like 'pk\\_%')
                or (k.contype = 'f' and k.conname not like 'fk\\_%')
                or (k.contype = 'u' and k.conname not like 'uq\\_%')
                or (k.contype = 'c' and k.conname not like 'ck\\_%')
                or (k.contype = 'x' and k.conname not like 'ex\\_%')
            """);

    assertThat(violations).isEmpty();
  }

  @Test
  void everyIndex_isNamedWithTypePrefix() {
    List<String> violations =
        violations(
            """
            select own.relname || ': ' || i.relname
              from own
              join pg_index x on x.indrelid = own.oid
              join pg_class i on i.oid = x.indexrelid
             where i.relname not like 'pk\\_%'
               and i.relname not like 'uq\\_%'
               and i.relname not like 'ix\\_%'
               and i.relname not like 'ex\\_%'
            """);

    assertThat(violations).isEmpty();
  }

  @Test
  void everyForeignKey_isIndexedAndStatesItsDeleteRule() {
    List<String> violations =
        violations(
            """
            select own.relname || ': ' || k.conname || ' has no index starting with its columns'
              from own
              join pg_constraint k on k.conrelid = own.oid and k.contype = 'f'
             where not exists (
                   select 1
                     from pg_index x
                    where x.indrelid = own.oid
                      and x.indisvalid
                      and x.indpred is null
                      and (x.indkey::int2[])[0:cardinality(k.conkey) - 1] = k.conkey)
            union all
            select own.relname || ': ' || k.conname || ' must say ON DELETE RESTRICT or CASCADE'
              from own
              join pg_constraint k on k.conrelid = own.oid and k.contype = 'f'
             where k.confdeltype not in ('r', 'c')
            """);

    assertThat(violations).isEmpty();
  }

  @Test
  void everyTenantOwnedTable_hasRequiredTenantForeignKeyAndLeadingIndex() {
    List<String> violations =
        violations(
            """
            select own.relname || ' has no tenant_id column'
              from own
             where own.relname not in %s
               and not exists (
                   select 1
                     from pg_attribute a
                    where a.attrelid = own.oid and a.attname = 'tenant_id' and not a.attisdropped)
            union all
            select own.relname
              from own
              join pg_attribute a
                on a.attrelid = own.oid and a.attname = 'tenant_id' and not a.attisdropped
             where (not a.attnotnull and own.relname not in %s)
                or not exists (
                   select 1
                     from pg_constraint k
                    where k.conrelid = own.oid
                      and k.contype = 'f'
                      and k.conkey = array[a.attnum]
                      and k.confrelid = 'tenants'::regclass)
                or not exists (
                   select 1
                     from pg_index x
                    where x.indrelid = own.oid
                      and x.indisvalid
                      and x.indpred is null
                      and x.indkey[0] = a.attnum)
            """
                .formatted(GLOBAL_TABLES, GLOBAL_TABLES));

    assertThat(violations).isEmpty();
  }

  /** A new tenant-owned table's migration ends with {@code CALL isolate_tenant_rows('...')}. */
  @Test
  void everyTenantOwnedTable_isHeldToItsTenantByRowLevelSecurity() {
    List<String> violations =
        violations(
            """
            select own.relname || ' is not held to its tenant by the tenant_isolation policy alone'
              from own
              join pg_attribute a
                on a.attrelid = own.oid and a.attname = 'tenant_id' and a.attnotnull
              join pg_class c on c.oid = own.oid
             where not c.relrowsecurity
                or not exists (
                   select 1
                     from pg_policy p
                    where p.polrelid = own.oid and p.polname = 'tenant_isolation'
                      and p.polcmd = '*'
                      and pg_get_expr(p.polqual, p.polrelid) like '%tenant_id = %')
                -- A second policy would let through what this one holds back.
                or exists (
                   select 1
                     from pg_policy p
                    where p.polrelid = own.oid and p.polname <> 'tenant_isolation')
            union all
            select c.relname || ' is a view that reads past its tables'' policies'
              from pg_class c
             where c.relnamespace = 'public'::regnamespace
               and c.relkind = 'v'
               and not exists (
                   select 1 from pg_depend d
                    where d.classid = 'pg_class'::regclass and d.objid = c.oid
                      and d.deptype = 'e')
               and not coalesce('security_invoker=true' = any (c.reloptions), false)
            """);

    assertThat(violations).isEmpty();
  }

  @Test
  void referencesBetweenTenantOwnedTables_carryTheTenant() {
    assertThat(violations(SINGLE_TENANT_REFERENCES)).isEmpty();
  }

  @Test
  void referenceWithoutTheTenant_isReported() {
    // Creating tables takes the schema owner; the application's login may not (KAN-209).
    DataSource owner =
        new SimpleDriverDataSource(
            new Driver(),
            schemaOwner.getJdbcUrl(),
            schemaOwner.getUsername(),
            schemaOwner.getPassword());
    JdbcClient asOwner = JdbcClient.create(owner);
    TransactionTemplate rolledBack =
        new TransactionTemplate(new DataSourceTransactionManager(owner));
    List<String> violations =
        rolledBack.execute(status -> {
          status.setRollbackOnly();
          asOwner
              .sql(
                  """
                  create table probe_parents (
                    id uuid primary key, tenant_id uuid not null, unique (tenant_id, id));
                  create table probe_loose (
                    id uuid primary key, tenant_id uuid not null,
                    parent_id uuid references probe_parents (id));
                  create table probe_tight (
                    id uuid primary key, tenant_id uuid not null, parent_id uuid,
                    foreign key (tenant_id, parent_id) references probe_parents (tenant_id, id));
                  """)
              .update();
          return violations(asOwner, SINGLE_TENANT_REFERENCES);
        });

    assertThat(violations).singleElement(as(STRING)).startsWith("probe_loose: ");
  }

  private List<String> violations(String query) {
    return violations(jdbc, query);
  }

  private static List<String> violations(JdbcClient client, String query) {
    return client
        .sql("with own as (%s) %s order by 1".formatted(OWN_TABLES, query))
        .query(String.class)
        .list();
  }

  /** A location's or an order's history is never deleted with it (ADR 0011, KAN-292). */
  @Test
  void history_isNeverDeletedWithItsLocationOrOrder() {
    List<String> cascades =
        jdbc.sql(
                """
                select conrelid::regclass || '.' || conname
                  from pg_constraint
                 where contype = 'f'
                   and confdeltype = 'c'
                   and confrelid in ('tenants'::regclass, 'locations'::regclass, 'orders'::regclass)
                   and conrelid in (
                       'orders'::regclass, 'payments'::regclass, 'refunds'::regclass,
                       'disputes'::regclass, 'loyalty_orders'::regclass,
                       'loyalty_ledger_entries'::regclass, 'coupon_redemptions'::regclass,
                       'integration_events'::regclass, 'location_subscriptions'::regclass,
                       'location_subscription_events'::regclass, 'reviews'::regclass,
                       'print_jobs'::regclass)
                """)
            .query(String.class)
            .list();

    assertThat(cascades).isEmpty();
  }
}

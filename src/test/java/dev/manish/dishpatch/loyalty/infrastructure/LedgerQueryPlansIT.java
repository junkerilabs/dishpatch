package dev.manish.dishpatch.loyalty.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The plans PostgreSQL picks for the staff ledger lists (KAN-128) against a restaurant with a few
 * thousand ledger rows: every member's rows and the redemptions are read newest first from the
 * indexes V424 adds, and one member's rows from the member's index, rather than by sorting the
 * whole ledger. The SQL is the lists' own, with the first page's limit.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerQueryPlansIT {

  private static final int MEMBERS = 40;
  private static final int ROWS = 6000;
  private static final int PAGE = 26;

  @Autowired private TenantRepository tenantRepository;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private DataSource dataSource;
  @Autowired private ObjectProvider<FlywayConnectionDetails> migrationLogin;

  private JdbcClient jdbc;
  private Tenant tenant;
  private final List<UUID> members = new ArrayList<>();

  @BeforeAll
  void seed() {
    jdbc = JdbcClient.create(dataSource);
    tenant =
        TwoTenants.create(
                tenantRepository, "lqp-%s".formatted(UUID.randomUUID().toString().substring(0, 8)))
            .owner();
    for (int i = 0; i < MEMBERS; i++) {
      UUID user = UUID.randomUUID();
      jdbc.sql(
              """
              insert into users (id, tenant_id, email, password_hash, name)
              values (:id, :tenantId, :email, 'not-a-real-hash', :name)
              """)
          .param("id", user)
          .param("tenantId", tenant.getId())
          .param("email", TestData.email())
          .param("name", TestData.fullName())
          .update();
      members.add(TwoTenants.as(tenant, () -> ledger.memberFor(user).getId()));
    }
    // Rows go straight into the ledger: the plans depend on the rows, not on the balances.
    jdbc.sql(
            """
            with numbered as (
              select id, row_number() over (order by id) - 1 as n
                from loyalty_members where tenant_id = :tenantId)
            insert into loyalty_ledger_entries
                   (id, tenant_id, member_id, entry_type, points, balance_after, source_type,
                    source_id, created_at)
            select gen_random_uuid(), :tenantId,
                   (select id from numbered where n = g % :memberCount),
                   case when g % 10 = 0 then 'REDEEM' else 'EARN' end,
                   case when g % 10 = 0 then -10 else 10 end,
                   0, 'ORDER', gen_random_uuid(), now() - make_interval(mins => g)
              from generate_series(1, :rows) g
            """)
        .param("tenantId", tenant.getId())
        .param("memberCount", MEMBERS)
        .param("rows", ROWS)
        .update();
    // Fresh statistics, as autovacuum gathers on a live database. Only the tables' owner may
    // analyze them, and that is the login the migrations run as.
    JdbcClient.create(owner())
        .sql("analyze loyalty_ledger_entries, loyalty_members, users")
        .update();
  }

  @Test
  void everyMembersRows_areReadNewestFirstFromTheTimeIndex() {
    assertThat(plan(LedgerReports.entriesSql(""), null))
        .contains("ix_loyalty_ledger_entries_tenant_id_created_at_id")
        .doesNotContain("Sort Key: e.created_at");
  }

  @Test
  void oneMembersRows_areReadFromTheMembersIndex() {
    assertThat(plan(LedgerReports.entriesSql(" AND e.member_id = :memberId"), members.getFirst()))
        .contains("ix_loyalty_ledger_entries_tenant_id_member_id_created_at");
  }

  @Test
  void redemptions_areReadNewestFirstFromThePartialIndex() {
    assertThat(
            plan(
                LedgerReports.redemptionsSql(" AND %s".formatted(LedgerReports.NOT_REVERSED)),
                null))
        .contains("ix_loyalty_ledger_entries_tenant_id_redeem_created_at_id")
        .doesNotContain("Sort Key: e.created_at");
  }

  /** The migrations' login, or the application's when the migrations run as that one. */
  private DataSource owner() {
    FlywayConnectionDetails login = migrationLogin.getIfAvailable();
    if (login == null || login.getJdbcUrl() == null || login.getUsername() == null) {
      return dataSource;
    }
    return new DriverManagerDataSource(
        login.getJdbcUrl(), login.getUsername(), login.getPassword());
  }

  private String plan(String sql, UUID memberId) {
    JdbcClient.StatementSpec explain =
        jdbc.sql("explain %s".formatted(sql))
            .param("tenantId", tenant.getId())
            .param("limit", PAGE);
    if (memberId != null) {
      explain = explain.param("memberId", memberId);
    }
    return String.join("\n", explain.query(String.class).list());
  }
}

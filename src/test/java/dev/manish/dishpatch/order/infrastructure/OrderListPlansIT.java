package dev.manish.dishpatch.order.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checks that each shape of the order list (KAN-97) can be read from an index in list order, so a
 * page stays fast however many orders a restaurant has. Sequential scans are switched off for the
 * check, so the planner shows which index serves the query even on an empty table.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class OrderListPlansIT {

  private static final String LIST =
      """
      EXPLAIN SELECT o.id FROM orders o WHERE o.tenant_id = '%s' %s
       ORDER BY o.placed_at DESC, o.id DESC LIMIT 21
      """;

  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "every location | | ix_orders_tenant_id_placed_at_id",
        "one location | AND o.location_id = '%s' | ix_orders_tenant_id_location_id_placed_at_id",
        "a customer | AND o.customer_id = '%s' | ix_orders_tenant_id_customer_id_placed_at_id",
        "a later page | AND o.location_id = '%s' AND o.placed_at < now()"
            + " | ix_orders_tenant_id_location_id_placed_at_id"
      })
  void eachListShape_readsFromItsIndex(String shape, String filter, String index) {
    String where = filter == null ? "" : filter.formatted(UUID.randomUUID());
    String sql = LIST.formatted(UUID.randomUUID(), where);

    List<String> plan =
        transaction.execute(status -> {
          jdbc.execute("SET LOCAL enable_seqscan = off");
          return jdbc.queryForList(sql, String.class);
        });

    assertThat(String.join("\n", plan)).as(shape).contains(index);
  }
}

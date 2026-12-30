package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.TillOrders;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** Reads the totals of a till's orders. */
@Repository
public class TillOrderQueries implements TillOrders {

  private static final String BETWEEN =
      """
      SELECT coalesce(sum(CASE WHEN o.placed_at BETWEEN :from AND :to
                                AND o.status <> 'CANCELLED' THEN o.discount END), 0) AS discounts,
             count(CASE WHEN o.placed_at BETWEEN :from AND :to
                         AND o.status <> 'CANCELLED' AND o.discount > 0 THEN 1 END)
               AS discounted_orders,
             coalesce(sum(CASE WHEN h.changed_at IS NOT NULL THEN o.total END), 0) AS cancelled,
             count(h.changed_at) AS cancelled_orders
        FROM orders o
        LEFT JOIN order_status_history h
          ON h.tenant_id = o.tenant_id AND h.order_id = o.id AND h.to_status = 'CANCELLED'
         AND h.changed_at BETWEEN :from AND :to
       WHERE o.tenant_id = :tenantId AND o.device_id = :deviceId
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the current tenant
   */
  TillOrderQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Totals between(UUID deviceId, Instant from, Instant to) {
    return jdbc.sql(BETWEEN)
        .param("deviceId", deviceId)
        .param("from", Timestamp.from(from))
        .param("to", Timestamp.from(to))
        .query((row, index) ->
            new Totals(
                row.getBigDecimal("discounts"),
                row.getInt("discounted_orders"),
                row.getBigDecimal("cancelled"),
                row.getInt("cancelled_orders")))
        .single();
  }
}

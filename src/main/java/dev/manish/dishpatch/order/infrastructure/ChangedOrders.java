package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Finds the orders that changed lately, for a live screen that connects again (KAN-107). The
 * order's own last change covers its status, payment, refunds and time alike, which the status
 * history would not.
 */
@Repository
public class ChangedOrders {

  // What the kitchen did is kept beside the order (KAN-370), so it counts as a change too.
  private static final String AT_LOCATION =
      """
      SELECT id, status, channel, awaits_payment, max(changed_at) AS updated_at
        FROM (SELECT id, status, channel, updated_at AS changed_at,
                     payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED')
                         AS awaits_payment
                FROM orders
               WHERE tenant_id = :tenantId AND location_id = :locationId AND updated_at > :since
               UNION ALL
              SELECT o.id, o.status, o.channel, t.updated_at,
                     o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED')
                FROM kitchen_tickets t
                JOIN orders o ON o.tenant_id = t.tenant_id AND o.id = t.order_id
               WHERE t.tenant_id = :tenantId AND t.location_id = :locationId
                 AND t.updated_at > :since) c
       GROUP BY id, status, channel, awaits_payment
       ORDER BY updated_at, id
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final String ONE_ORDER =
      """
      SELECT id, status, channel, updated_at,
             payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED')
                 AS awaits_payment
        FROM orders
       WHERE tenant_id = :tenantId AND id = :orderId AND updated_at > :since
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the query.
   *
   * @param jdbc SQL for the current tenant
   */
  ChangedOrders(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * A location's orders that changed after a time, the earliest change first.
   *
   * @param locationId the location
   * @param since the time
   * @param limit the most orders to return
   * @return the orders
   */
  @BoundedResult("at most the limit asked for")
  public List<ChangedOrder> atLocation(UUID locationId, Instant since, int limit) {
    return jdbc.sql(AT_LOCATION)
        .param("locationId", locationId)
        .param("since", Timestamp.from(since))
        .param("limit", limit)
        .query(ChangedOrders::changed)
        .list();
  }

  /**
   * One order, when it changed after a time.
   *
   * @param orderId the order
   * @param since the time
   * @return the order, or an empty list
   */
  @BoundedResult("one order at most")
  public List<ChangedOrder> order(UUID orderId, Instant since) {
    return jdbc.sql(ONE_ORDER)
        .param("orderId", orderId)
        .param("since", Timestamp.from(since))
        .query(ChangedOrders::changed)
        .list();
  }

  private static ChangedOrder changed(ResultSet row, int number) throws SQLException {
    return new ChangedOrder(
        row.getObject("id", UUID.class),
        OrderStatus.valueOf(row.getString("status")),
        OrderChannel.valueOf(row.getString("channel")),
        row.getTimestamp("updated_at").toInstant(),
        row.getBoolean("awaits_payment"));
  }

  /**
   * An order that changed.
   *
   * @param orderId the order
   * @param status its status now
   * @param channel where it was placed
   * @param changedAt when its last change began
   * @param awaitsPayment whether its card payment has not arrived
   */
  public record ChangedOrder(
      UUID orderId,
      OrderStatus status,
      OrderChannel channel,
      Instant changedAt,
      boolean awaitsPayment) {}
}

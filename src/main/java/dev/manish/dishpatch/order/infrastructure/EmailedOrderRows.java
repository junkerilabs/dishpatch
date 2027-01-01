package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.EmailOrderComparison.Entry;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** The orders that came from other places, as far as an email could tell of them (KAN-443). */
@Repository
public class EmailedOrderRows {

  private static final String PLACED =
      """
      SELECT o.channel, o.external_id, o.external_number, o.placed_at, o.total,
             (SELECT coalesce(sum(i.quantity), 0) FROM order_items i
               WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id) AS dishes
        FROM orders o
       WHERE o.tenant_id = :tenantId AND o.location_id = :locationId
         AND o.channel IN (:channels) AND o.placed_at >= :from AND o.placed_at < :to
       ORDER BY o.placed_at, o.id
       FETCH FIRST :limit ROWS ONLY
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the rows.
   *
   * @param jdbc SQL for the current tenant
   */
  EmailedOrderRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The orders of some places that were made in a time.
   *
   * @param locationId the location
   * @param channels the places
   * @param from the earliest
   * @param to before then
   * @param limit the most to return
   * @return the orders, the oldest first
   */
  @BoundedResult("at most the limit asked for")
  public List<Entry> placed(
      UUID locationId, Set<OrderChannel> channels, Instant from, Instant to, int limit) {
    return jdbc.sql(PLACED)
        .param("locationId", locationId)
        .param("channels", channels.stream().map(OrderChannel::name).toList())
        .param("from", from.atOffset(ZoneOffset.UTC))
        .param("to", to.atOffset(ZoneOffset.UTC))
        .param("limit", limit)
        .query((row, number) ->
            new Entry(
                OrderChannel.valueOf(row.getString("channel")),
                row.getString("external_id"),
                row.getString("external_number"),
                row.getObject("placed_at", OffsetDateTime.class).toInstant(),
                row.getInt("dishes"),
                row.getBigDecimal("total")))
        .list();
  }
}

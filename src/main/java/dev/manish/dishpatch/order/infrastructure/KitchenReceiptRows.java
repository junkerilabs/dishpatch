package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Notes which orders a kitchen has (KAN-462). It leaves the order's version alone, so nobody who is
 * changing the order at the same moment has to start over.
 */
@Component
public class KitchenReceiptRows {

  // The API says times to the millisecond, so that is how far they are compared. Once noted, the
  // same receipt again writes nothing.
  private static final String RECEIVED =
      """
      UPDATE orders SET kitchen_received_at = :at
       WHERE tenant_id = :tenantId AND id = :id AND location_id = :locationId
         AND date_trunc('milliseconds', changed_at)
             IS NOT DISTINCT FROM date_trunc('milliseconds', CAST(:changedAt AS timestamptz))
         AND (kitchen_received_at IS NULL OR kitchen_received_at < changed_at)
      """;

  /**
   * What the till warns of while somebody works at it, for one that is locked. The program brings
   * an order for later half an hour ahead. Orders made elsewhere came by way of the program.
   */
  private static final String MISSING =
      """
      SELECT id, order_number, placed_at FROM orders
       WHERE tenant_id = :tenantId AND location_id = :locationId
         AND status IN ('CONFIRMED', 'PREPARING') AND placed_at >= :since
         AND channel IN ('WEBSITE', 'TILL', 'APP')
         AND (kitchen_received_at IS NULL OR kitchen_received_at < changed_at)
         AND greatest(placed_at, changed_at, kitchen_at, requested_time - INTERVAL '30 minutes')
             <= :waited
       ORDER BY placed_at, id
       FETCH FIRST :limit ROWS ONLY
      """;

  private final TenantJdbc jdbc;

  KitchenReceiptRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Notes that the kitchen has an order as it is now. One that is not at the location, or that
   * staff changed since, is passed over.
   *
   * @param locationId the location
   * @param orderId the order
   * @param changedAt when staff had last changed what the kitchen has, or empty when they had not
   * @param at the time
   */
  public void received(UUID locationId, UUID orderId, Optional<Instant> changedAt, Instant at) {
    jdbc.sql(RECEIVED)
        .param("locationId", locationId)
        .param("id", orderId)
        .param(
            "changedAt",
            changedAt.map(time -> time.atOffset(ZoneOffset.UTC)).orElse(null),
            Types.TIMESTAMP_WITH_TIMEZONE)
        .param("at", at.atOffset(ZoneOffset.UTC))
        .update();
  }

  /**
   * The orders that should be in the kitchen and were not confirmed, the oldest first.
   *
   * @param locationId the location
   * @param since an order placed earlier is not the program's
   * @param waited an order that the kitchen was to have only after this still has time
   * @param limit the most to return
   * @return the orders
   */
  @BoundedResult("at most the limit asked for")
  public List<Missing> missing(UUID locationId, Instant since, Instant waited, int limit) {
    return jdbc.sql(MISSING)
        .param("locationId", locationId)
        .param("since", since.atOffset(ZoneOffset.UTC))
        .param("waited", waited.atOffset(ZoneOffset.UTC))
        .param("limit", limit)
        .query((row, number) ->
            new Missing(
                row.getObject("id", UUID.class),
                row.getString("order_number"),
                row.getObject("placed_at", OffsetDateTime.class).toInstant()))
        .list();
  }

  /**
   * An order that the kitchen lacks.
   *
   * @param orderId the order
   * @param orderNumber its number
   * @param placedAt when it was placed
   */
  public record Missing(UUID orderId, String orderNumber, Instant placedAt) {}
}

package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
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
}

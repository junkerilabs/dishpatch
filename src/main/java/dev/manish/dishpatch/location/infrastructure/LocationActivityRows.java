package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.LocationActivity;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Reads the bound tenant's recent orders and payouts for a page of locations at once (KAN-320),
 * from the order and payment modules' published views (ADR 0002).
 */
@Component
public class LocationActivityRows {

  private final TenantJdbc jdbc;

  LocationActivityRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Each location's activity.
   *
   * @param locationIds the locations
   * @param ordersSince the earliest order counted
   * @return the activity by location id
   */
  public Map<UUID, LocationActivity> find(Collection<UUID> locationIds, Instant ordersSince) {
    if (locationIds.isEmpty()) {
      return Map.of();
    }
    return jdbc
        .sql(
            """
            SELECT l.location_id,
                   CASE WHEN p.payouts_on THEN TRUE ELSE FALSE END AS payouts_on,
                   (SELECT COUNT(*) FROM order_counted_orders o
                     WHERE o.tenant_id = l.tenant_id AND o.location_id = l.location_id
                       AND o.placed_at >= :ordersSince) AS orders
              FROM location_directory l
              LEFT JOIN payment_payout_directory p
                     ON p.tenant_id = l.tenant_id AND p.location_id = l.location_id
             WHERE l.tenant_id = :tenantId AND l.location_id IN (:locationIds)
            """)
        .param("ordersSince", ordersSince.atOffset(ZoneOffset.UTC))
        .param("locationIds", locationIds)
        .query((row, index) ->
            new LocationActivity(
                row.getObject("location_id", UUID.class),
                row.getBoolean("payouts_on"),
                row.getLong("orders")))
        .stream()
        .collect(Collectors.toMap(LocationActivity::locationId, Function.identity()));
  }
}

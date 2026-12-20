package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Finds the delivery zones of a location that cover a point, with PostGIS. Plain SQL through {@link
 * TenantJdbc} because a radius in metres needs PostGIS's geography type, which JPQL cannot cast to.
 */
@Component
public class DeliveryZoneMatches {

  // ST_DWithin on geography measures metres on the spheroid; ST_Covers counts the edge as inside.
  // The OR stays inside parentheses so the tenant predicate limits every row (TenantJdbc).
  private static final String COVERING =
      """
      SELECT z.id
      FROM delivery_zones z
      JOIN locations l ON l.tenant_id = z.tenant_id AND l.id = z.location_id
      WHERE z.tenant_id = :tenantId
        AND z.location_id = :locationId
        AND (
          (z.kind = 'AREA'
            AND ST_Covers(z.area, ST_SetSRID(ST_MakePoint(:longitude, :latitude), 4326)))
          OR (z.kind = 'RADIUS'
            AND l.point IS NOT NULL
            AND ST_DWithin(
              l.point::geography,
              ST_SetSRID(ST_MakePoint(:longitude, :latitude), 4326)::geography,
              z.radius_meters)))
      ORDER BY COALESCE(z.delivery_fee, l.delivery_fee), z.name, z.id
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the query.
   *
   * @param jdbc runs it for the current tenant
   */
  DeliveryZoneMatches(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The zones of a location that cover a point, cheapest delivery first.
   *
   * @param locationId the location
   * @param point where the customer is
   * @return the ids of the covering zones, cheapest first, then by name
   */
  public List<UUID> covering(UUID locationId, Coordinates point) {
    return jdbc.sql(COVERING)
        .param("locationId", locationId)
        .param("latitude", point.latitude())
        .param("longitude", point.longitude())
        .query(UUID.class)
        .list();
  }
}

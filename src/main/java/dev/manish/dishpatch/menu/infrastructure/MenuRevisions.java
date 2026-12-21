package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Types;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Raises and reads the menu revision counters (KAN-87). Raising happens in the caller's
 * transaction; concurrent changes wait for each other on the counter row, so every committed change
 * gets its own number.
 */
@Component
public class MenuRevisions {

  private static final String RAISE =
      """
      INSERT INTO menu_revisions AS r (id, tenant_id, location_id, revision)
      VALUES (:id, :tenantId, :locationId, 1)
      ON CONFLICT (tenant_id, location_key) DO UPDATE
         SET revision = r.revision + 1
       WHERE r.tenant_id = :tenantId
      RETURNING r.revision
      """;

  private static final String CURRENT =
      """
      SELECT coalesce(max(CASE WHEN location_id IS NULL THEN revision END), 0) AS brand,
             coalesce(max(CASE WHEN location_id IS NOT NULL THEN revision END), 0) AS location
        FROM menu_revisions
       WHERE tenant_id = :tenantId
         AND (location_id IS NULL OR location_id = :locationId)
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the counters.
   *
   * @param jdbc runs the statements for the current tenant
   */
  public MenuRevisions(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Raises a counter by one, creating it at 1.
   *
   * @param locationId the location whose own menu changed, or {@code null} for the brand-wide menu
   * @return the new revision
   */
  public long raise(UUID locationId) {
    return jdbc.sql(RAISE)
        .param("id", UUID.randomUUID())
        .param("locationId", locationId, Types.OTHER)
        .query(Long.class)
        .single();
  }

  /**
   * The revisions a location's menu is built from: the brand-wide menu's and the location's own. A
   * counter that was never raised reads as 0.
   *
   * @param locationId the location
   * @return the two revisions
   */
  public Revisions current(UUID locationId) {
    return jdbc.sql(CURRENT)
        .param("locationId", locationId)
        .query((row, number) -> new Revisions(row.getLong("brand"), row.getLong("location")))
        .single();
  }

  /**
   * The revisions of the two parts of a location's menu.
   *
   * @param brand the brand-wide menu's revision
   * @param location the location's own menu's revision
   */
  public record Revisions(long brand, long location) {}
}

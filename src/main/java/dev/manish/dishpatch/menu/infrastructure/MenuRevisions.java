package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Types;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Raises the menu revision counters (KAN-87) in the caller's transaction. Concurrent changes wait
 * for each other on the counter row, so every committed change gets its own number.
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
}

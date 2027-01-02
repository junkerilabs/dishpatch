package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The restaurant's open locations, from the location module's published view (ADR 0002). */
@Component
public class OpenLocations {

  private static final int MOST = 200;

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc runs the SQL in the current tenant
   */
  OpenLocations(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The locations, the oldest first. The first one gives the restaurant's clock, and the address of
   * an email to a guest who ordered nowhere yet.
   *
   * @return their ids
   */
  public List<UUID> oldestFirst() {
    return jdbc.sql(
            """
            SELECT location_id
              FROM location_directory
             WHERE tenant_id = :tenantId
             ORDER BY opened_at, location_id
             FETCH FIRST :most ROWS ONLY
            """)
        .param("most", MOST)
        .query(UUID.class)
        .list();
  }
}

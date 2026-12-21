package dev.manish.dishpatch.support;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Locations for tests in modules that only point at one; the location API has no create yet. */
// skipcq: JAVA-W1088 A test-data helper, not a test class; the Test prefix names what it holds.
public final class TestLocations {

  private TestLocations() {}

  /**
   * Inserts an active location with the required columns only.
   *
   * @param jdbc the database
   * @param tenantId the tenant that owns it
   * @return the location id
   */
  public static UUID insert(JdbcClient jdbc, UUID tenantId) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into locations (id, tenant_id, slug, name, address_line1, city, region,
                                   postal_code, country_code, phone, time_zone, currency,
                                   order_prefix)
            values (:id, :tenantId, :slug, 'Downtown', '1 Main St', 'Springfield', 'IL',
                    '62701', 'US', '+12175550100', 'America/Chicago', 'USD', 'DT')
            """)
        .param("id", id)
        .param("tenantId", tenantId)
        .param("slug", "loc-" + id.toString().substring(0, 8))
        .update();
    return id;
  }

  /**
   * Archives a location, as deleting it through the location API will.
   *
   * @param jdbc the database
   * @param locationId the location
   */
  public static void archive(JdbcClient jdbc, UUID locationId) {
    jdbc.sql("update locations set archived_at = now() where id = :id")
        .param("id", locationId)
        .update();
  }
}

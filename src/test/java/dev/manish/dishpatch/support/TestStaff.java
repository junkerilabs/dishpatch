package dev.manish.dishpatch.support;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Staff members and managers who work at a location (KAN-77), for tests whose callers must pass the
 * location check (BR-007). Owners need no row: they act at every location.
 */
public final class TestStaff {

  private TestStaff() {}

  /**
   * Saves a user who works at the location. The password hash is a placeholder: these users sign in
   * with tokens a test issues, never with a password.
   *
   * @param jdbc the database
   * @param tenantId the tenant
   * @param locationId the location they work at
   * @return the user id, for the token's subject
   */
  public static UUID assignedTo(JdbcClient jdbc, UUID tenantId, UUID locationId) {
    UUID userId = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', 'Staff member')
            """)
        .param("id", userId)
        .param("tenantId", tenantId)
        .param("email", TestData.email())
        .update();
    assign(jdbc, tenantId, userId, locationId);
    return userId;
  }

  /**
   * Assigns an existing staff member or manager to a location, as an owner does through the API.
   *
   * @param jdbc the database
   * @param tenantId the tenant
   * @param userId the user
   * @param locationId the location they work at from now on
   */
  public static void assign(JdbcClient jdbc, UUID tenantId, UUID userId, UUID locationId) {
    jdbc.sql(
            """
            insert into user_locations (id, tenant_id, user_id, location_id)
            values (:id, :tenantId, :userId, :locationId)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenantId)
        .param("userId", userId)
        .param("locationId", locationId)
        .update();
  }
}

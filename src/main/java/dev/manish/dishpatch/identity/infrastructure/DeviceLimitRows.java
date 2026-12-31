package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.DeviceAllowance;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** How many devices the current tenant's locations may have paired, and have. */
@Component
public class DeviceLimitRows {

  /** Orders that are being placed at the location only read the row's key, so they don't wait. */
  private static final String LOCK_LOCATION =
      """
      SELECT id FROM locations
       WHERE tenant_id = :tenantId AND id = :locationId AND archived_at IS NULL
         FOR NO KEY UPDATE
      """;

  private static final String READ =
      """
      SELECT coalesce(x.max_devices, :standard) AS max_devices,
             (SELECT count(*) FROM devices d
               WHERE d.tenant_id = l.tenant_id AND d.location_id = l.id
                 AND d.unpaired_at IS NULL
                 AND d.kind IN ('TILL', 'KITCHEN')) AS paired
        FROM locations l
        LEFT JOIN device_limits x ON x.tenant_id = l.tenant_id AND x.location_id = l.id
       WHERE l.tenant_id = :tenantId AND l.id = :locationId AND l.archived_at IS NULL
      """;

  private static final String HAS_PROGRAM =
      """
      SELECT EXISTS (
        SELECT 1 FROM devices
         WHERE tenant_id = :tenantId AND location_id = :locationId AND kind = :kind
           AND unpaired_at IS NULL)
      """;

  private static final String SAVE =
      """
      INSERT INTO device_limits (id, tenant_id, location_id, max_devices)
      SELECT :id, l.tenant_id, l.id, :maxDevices
        FROM locations l WHERE l.tenant_id = :tenantId AND l.id = :locationId
      ON CONFLICT (tenant_id, location_id) DO UPDATE SET max_devices = EXCLUDED.max_devices
      """;

  private final TenantJdbc jdbc;

  /**
   * Reads and writes the limits.
   *
   * @param jdbc runs the statements
   */
  DeviceLimitRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Locks a location until the transaction ends, so that devices are paired there one at a time.
   * Call it before {@link #read}: a count taken while waiting for the lock misses the device that
   * was paired meanwhile.
   *
   * @param locationId the location
   * @return whether the tenant has this location open
   */
  public boolean lock(UUID locationId) {
    return jdbc.sql(LOCK_LOCATION)
        .param("locationId", locationId)
        .query(UUID.class)
        .optional()
        .isPresent();
  }

  /**
   * A location's limit and how many devices it has paired.
   *
   * @param locationId the location
   * @param standard the limit of a location that has none of its own
   * @return both, or empty when the tenant has no such location open
   */
  public Optional<DeviceAllowance> read(UUID locationId, int standard) {
    return jdbc.sql(READ)
        .param("locationId", locationId)
        .param("standard", standard)
        .query(
            (row, number) -> new DeviceAllowance(row.getInt("max_devices"), row.getInt("paired")))
        .optional();
  }

  /**
   * Whether a location has a program of a kind paired. Call {@link #lock} first, as for a count.
   *
   * @param locationId the location
   * @param kind the kind of program
   * @return true when it has one
   */
  public boolean hasProgram(UUID locationId, DeviceKind kind) {
    return jdbc.sql(HAS_PROGRAM)
        .param("locationId", locationId)
        .param("kind", kind.name())
        .query(Boolean.class)
        .single();
  }

  /**
   * Gives a location a limit of its own.
   *
   * @param locationId the location
   * @param limit how many devices it may have paired at once
   */
  public void save(UUID locationId, int limit) {
    jdbc.sql(SAVE)
        .param("id", UUID.randomUUID())
        .param("locationId", locationId)
        .param("maxDevices", limit)
        .update();
  }
}

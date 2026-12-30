package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The codes that pair a device (KAN-386). Using one deletes its row in the same statement that
 * reads it, so of two devices with one code only the first is paired.
 */
@Component
public class DevicePairingCodeRows {

  private static final String INSERT =
      """
      INSERT INTO device_pairing_codes (id, tenant_id, location_id, name, kind, code_hash,
        created_by, expires_at)
      SELECT :id, u.tenant_id, :locationId, :name, :kind, :codeHash, u.id, :expiresAt
        FROM users u WHERE u.tenant_id = :tenantId AND u.id = :createdBy
      """;

  /** Only while whoever made the code could still pair a device. */
  private static final String TAKE =
      """
      DELETE FROM device_pairing_codes c
       WHERE c.tenant_id = :tenantId AND c.code_hash = :codeHash AND c.expires_at > :now
         AND EXISTS (SELECT 1 FROM users u
                       JOIN user_roles r ON r.tenant_id = u.tenant_id AND r.user_id = u.id
                      WHERE u.tenant_id = c.tenant_id AND u.id = c.created_by
                        AND u.status = 'ACTIVE' AND r.role IN ('OWNER', 'MANAGER'))
      RETURNING c.location_id, c.name, c.kind, c.created_by
      """;

  /**
   * Reads the few codes there are from start to end: they last minutes and the nightly cleanup
   * removes the rest. Index code_hash if the table ever grows large.
   */
  private static final String FIND_TENANT =
      """
      SELECT tenant_id FROM device_pairing_codes
       WHERE code_hash = :codeHash AND expires_at > :now
      """;

  private final TenantJdbc jdbc;

  /**
   * Reads and writes the codes.
   *
   * @param jdbc runs the statements
   */
  DevicePairingCodeRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Keeps a new code.
   *
   * @param codeHash the code's SHA-256 hash, as 64 lower-case hex digits
   * @param device the device it pairs
   * @param expiresAt when it stops working
   */
  public void insert(String codeHash, NewDevice device, Instant expiresAt) {
    jdbc.sql(INSERT)
        .param("id", UUID.randomUUID())
        .param("locationId", device.locationId())
        .param("name", device.name())
        .param("kind", device.kind().name())
        .param("codeHash", codeHash)
        .param("createdBy", device.pairedBy())
        .param("expiresAt", utc(expiresAt))
        .update();
  }

  /**
   * Uses a code up.
   *
   * @param codeHash the hash of the code as typed
   * @param now the time
   * @return the device it pairs, or empty when the code is unknown, used or too old, or whoever
   *     made it may no longer pair devices
   */
  public Optional<NewDevice> take(String codeHash, Instant now) {
    return jdbc.sql(TAKE)
        .param("codeHash", codeHash)
        .param("now", utc(now))
        .query(DevicePairingCodeRows::device)
        .optional();
  }

  /**
   * The tenant a code belongs to, before any is bound. The code stays usable.
   *
   * @param codeHash the hash of the code as typed
   * @param now the time
   * @return the tenant, or empty when the code is unknown, used or too old, or when two restaurants
   *     drew the same one, which then pairs neither's device this way
   */
  public Optional<UUID> tenantOf(String codeHash, Instant now) {
    List<UUID> tenants =
        jdbc.acrossTenants(FIND_TENANT)
            .param("codeHash", codeHash)
            .param("now", utc(now))
            .query(UUID.class)
            .list();
    return tenants.size() == 1 ? Optional.of(tenants.getFirst()) : Optional.empty();
  }

  private static NewDevice device(ResultSet row, int number) throws SQLException {
    return new NewDevice(
        row.getObject("location_id", UUID.class),
        row.getString("name"),
        DeviceKind.valueOf(row.getString("kind")),
        row.getObject("created_by", UUID.class));
  }

  private static OffsetDateTime utc(Instant time) {
    return OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
  }

  /**
   * A device to pair.
   *
   * @param locationId the location
   * @param name what the restaurant calls it
   * @param kind what it is for
   * @param pairedBy the manager or owner who pairs it
   */
  public record NewDevice(UUID locationId, String name, DeviceKind kind, UUID pairedBy) {}
}

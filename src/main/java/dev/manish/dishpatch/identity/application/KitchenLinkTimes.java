package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.KitchenLinks;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps when each kitchen link (KAN-462), and each program that brings orders from outside
 * (KAN-453), was last heard from. It is written every few seconds, so it goes past the {@code
 * Device} entity, whose other changes must not wait for it or undo it.
 */
@Service
public class KitchenLinkTimes implements KitchenLinks {

  private static final String NOTE =
      """
      UPDATE devices SET kitchen_link_at = :at, heard_at = :at
       WHERE tenant_id = :tenantId AND id = :id AND unpaired_at IS NULL
      """;

  private static final String HEARD =
      """
      UPDATE devices SET heard_at = :at
       WHERE tenant_id = :tenantId AND id = :id AND unpaired_at IS NULL
      """;

  private static final String LATEST =
      """
      SELECT name, created_at, kitchen_link_at FROM devices
       WHERE tenant_id = :tenantId AND location_id = :locationId
         AND unpaired_at IS NULL AND kitchen_link_at IS NOT NULL
       ORDER BY kitchen_link_at DESC LIMIT 1
      """;

  private static final String PROGRAMS =
      """
      SELECT name, kind, heard_at FROM devices
       WHERE tenant_id = :tenantId AND location_id = :locationId
         AND unpaired_at IS NULL AND heard_at IS NOT NULL
       ORDER BY name, id
      """;

  private final TenantJdbc jdbc;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param jdbc the device table
   * @param clock when they are heard
   */
  public KitchenLinkTimes(TenantJdbc jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  @Transactional
  public void heardFrom(UUID deviceId) {
    note(NOTE, deviceId, now());
  }

  @Override
  @Transactional
  public void stopped(UUID deviceId) {
    note(NOTE, deviceId, null);
  }

  /**
   * Notes that a program which brings orders from outside is running.
   *
   * @param deviceId the program
   */
  @Transactional
  public void programRuns(UUID deviceId) {
    note(HEARD, deviceId, now());
  }

  /**
   * Notes that such a program was stopped on purpose, so nobody is to miss it.
   *
   * @param deviceId the program
   */
  @Transactional
  public void programStopped(UUID deviceId) {
    note(HEARD, deviceId, null);
  }

  /**
   * The programs that bring a location orders from outside and say that they are running.
   *
   * @param locationId the location
   * @return the programs, by name; one that never said so, or was stopped, is not among them
   */
  @Transactional(readOnly = true)
  public List<OrderProgram> programsAt(UUID locationId) {
    return jdbc.sql(PROGRAMS)
        .param("locationId", locationId)
        .query((row, number) ->
            new OrderProgram(
                row.getString("name"),
                DeviceKind.valueOf(row.getString("kind")),
                row.getObject("heard_at", OffsetDateTime.class).toInstant()))
        .list();
  }

  /**
   * The link that brings a location's orders to its kitchen.
   *
   * @param locationId the location
   * @return the one heard from last, or empty when the location has none
   */
  @Transactional(readOnly = true)
  public Optional<KitchenLink> at(UUID locationId) {
    return jdbc.sql(LATEST)
        .param("locationId", locationId)
        .query((row, number) ->
            new KitchenLink(
                row.getString("name"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("kitchen_link_at", OffsetDateTime.class).toInstant()))
        .optional();
  }

  private OffsetDateTime now() {
    return clock.instant().atOffset(ZoneOffset.UTC);
  }

  private void note(String statement, UUID deviceId, @Nullable OffsetDateTime at) {
    jdbc.sql(statement)
        .param("id", deviceId)
        .param("at", at, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
        .update();
  }

  /**
   * A device that brings a location's orders to its kitchen.
   *
   * @param name what the restaurant calls it
   * @param since when it was paired; it knows nothing of earlier orders
   * @param heardAt when it last said that it is running
   */
  public record KitchenLink(String name, Instant since, Instant heardAt) {}

  /**
   * A program that brings a location orders from outside.
   *
   * @param name what the restaurant calls it
   * @param kind what it is paired as
   * @param heardAt when it last said that it is running
   */
  public record OrderProgram(String name, DeviceKind kind, Instant heardAt) {}
}

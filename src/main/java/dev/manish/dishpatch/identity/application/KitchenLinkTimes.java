package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.KitchenLinks;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps when each kitchen link was last heard from (KAN-462). It is written every few seconds, so
 * it goes past the {@code Device} entity, whose other changes must not wait for it or undo it.
 */
@Service
public class KitchenLinkTimes implements KitchenLinks {

  private static final String NOTE =
      """
      UPDATE devices SET kitchen_link_at = :at
       WHERE tenant_id = :tenantId AND id = :id AND unpaired_at IS NULL
      """;

  private static final String LATEST =
      """
      SELECT name, created_at, kitchen_link_at FROM devices
       WHERE tenant_id = :tenantId AND location_id = :locationId
         AND unpaired_at IS NULL AND kitchen_link_at IS NOT NULL
       ORDER BY kitchen_link_at DESC LIMIT 1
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
    note(deviceId, clock.instant().atOffset(ZoneOffset.UTC));
  }

  @Override
  @Transactional
  public void stopped(UUID deviceId) {
    note(deviceId, null);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Instant> since(UUID locationId) {
    return at(locationId).map(KitchenLink::since);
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

  private void note(UUID deviceId, @Nullable OffsetDateTime at) {
    jdbc.sql(NOTE)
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
}

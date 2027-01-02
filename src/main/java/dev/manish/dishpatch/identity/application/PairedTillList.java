package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.PairedTills;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.StaffPinRepository;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tells other modules which tills a location has. */
@Service
class PairedTillList implements PairedTills {

  // Past the entity, as with KitchenLinkTimes, and written once for a till.
  private static final String ASKS_WHY =
      """
      UPDATE devices SET asks_why_since = :now
       WHERE tenant_id = :tenantId AND id = :id AND asks_why_since IS NULL
      """;

  private static final String HAS_ASKED =
      """
      SELECT count(*) FROM devices
       WHERE tenant_id = :tenantId AND id = :id AND asks_why_since IS NOT NULL
      """;

  private final DeviceRepository devices;
  private final StaffPinRepository pins;
  private final TenantJdbc jdbc;
  private final Clock clock;

  PairedTillList(DeviceRepository devices, StaffPinRepository pins, TenantJdbc jdbc, Clock clock) {
    this.devices = devices;
    this.pins = pins;
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public Set<UUID> at(UUID locationId) {
    return devices.findPairedIds(locationId, DeviceKind.TILL);
  }

  @Override
  @Transactional(readOnly = true)
  public Set<UUID> people(UUID locationId) {
    return pins.findForLocation(locationId).stream()
        .map(pin -> pin.getUser().getId())
        .collect(Collectors.toSet());
  }

  @Override
  @Transactional
  public void asksWhy(UUID deviceId) {
    jdbc.sql(ASKS_WHY)
        .param("id", deviceId)
        .param("now", clock.instant().atOffset(ZoneOffset.UTC))
        .update();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean hasAskedWhy(UUID deviceId) {
    return jdbc.sql(HAS_ASKED).param("id", deviceId).query(Integer.class).single() > 0;
  }
}

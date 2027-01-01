package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.PairedTills;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.StaffPinRepository;
import dev.manish.dishpatch.shared.security.DeviceKind;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tells other modules which tills a location has. */
@Service
class PairedTillList implements PairedTills {

  private final DeviceRepository devices;
  private final StaffPinRepository pins;

  PairedTillList(DeviceRepository devices, StaffPinRepository pins) {
    this.devices = devices;
    this.pins = pins;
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
}

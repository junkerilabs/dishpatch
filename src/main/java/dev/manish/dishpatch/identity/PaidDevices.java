package dev.manish.dishpatch.identity;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.DeviceKind;
import java.util.UUID;

/**
 * Whether a restaurant has the till or the kitchen screen it wants to pair a device for, since each
 * is a paid extra of a location (KAN-412). Identity asks; the platform, which keeps what
 * restaurants pay for, implements it.
 */
public interface PaidDevices {

  /**
   * Makes sure that a location of the bound tenant has the extra a new device needs. Devices that
   * are paired already are not asked about.
   *
   * @param locationId the location
   * @param kind the device
   * @throws DomainException with {@code EXTRA_NOT_ON} when it does not
   */
  void requireOn(UUID locationId, DeviceKind kind);
}

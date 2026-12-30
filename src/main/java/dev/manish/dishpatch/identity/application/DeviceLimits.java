package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.DeviceAllowance;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.infrastructure.DeviceLimitRows;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * How many tills and kitchen screens a location may have paired at once (KAN-362). Only an operator
 * changes it. Unpairing a device makes room for another; lowering the limit unpairs nothing.
 */
public class DeviceLimits {

  /** The highest limit there is, for the tills and kitchen screens of the largest location. */
  public static final int HIGHEST = 200;

  /** Audit action when an operator changes a location's limit. */
  static final String CHANGED = "DEVICE_LIMIT_CHANGED";

  private final DeviceLimitRows rows;
  private final DeviceProperties properties;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param rows the limits and the paired devices
   * @param properties the limit of a location that has none of its own
   * @param events where audit events are published
   */
  public DeviceLimits(
      DeviceLimitRows rows, DeviceProperties properties, ApplicationEventPublisher events) {
    this.rows = rows;
    this.properties = properties;
    this.events = events;
  }

  /**
   * A location's limit and how many devices it has paired.
   *
   * @param locationId the location
   * @return both
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location
   */
  @Transactional(readOnly = true)
  public DeviceAllowance at(UUID locationId) {
    return read(locationId);
  }

  /**
   * Changes how many devices a location may have, for an operator. The restaurant's own audit log
   * keeps who changed it and from what.
   *
   * @param locationId the location
   * @param limit how many devices it may have paired at once
   * @return the new limit and how many devices it has paired
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location
   */
  @Transactional
  public DeviceAllowance change(UUID locationId, int limit) {
    DeviceAllowance before = readLocked(locationId);
    rows.save(locationId, limit);
    events.publishEvent(
        new AuditEvent(CHANGED, AuditEvent.Outcome.SUCCESS, null, "location", locationId.toString())
            .withDetail(new ChangeSummary().add("Devices", before.limit(), limit).text()));
    return new DeviceAllowance(limit, before.paired());
  }

  /**
   * Makes sure that a location may have one more device, and keeps others from being paired there
   * until the caller's transaction ends.
   *
   * @param locationId the location
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location, or {@link IdentityErrorCode#DEVICE_LIMIT_REACHED} when it is full
   */
  @Transactional
  public void requireRoom(UUID locationId) {
    DeviceAllowance now = readLocked(locationId);
    if (!now.hasRoom()) {
      throw new DomainException(
          IdentityErrorCode.DEVICE_LIMIT_REACHED,
          ("This location has %d paired devices, and its limit is %d. "
                  + "Unpair one, or ask Coneeko for more.")
              .formatted(now.paired(), now.limit()));
    }
  }

  private DeviceAllowance readLocked(UUID locationId) {
    if (!rows.lock(locationId)) {
      throw noSuchLocation();
    }
    return read(locationId);
  }

  private DeviceAllowance read(UUID locationId) {
    return rows.read(locationId, properties.limitPerLocation())
        .orElseThrow(DeviceLimits::noSuchLocation);
  }

  private static DomainException noSuchLocation() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
  }
}

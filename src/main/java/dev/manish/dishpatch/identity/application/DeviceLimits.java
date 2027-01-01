package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.DeviceAllowance;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.infrastructure.DeviceLimitRows;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.security.DeviceKind;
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
  private final Branding branding;

  /**
   * Creates the use cases.
   *
   * @param rows the limits and the paired devices
   * @param properties the limit of a location that has none of its own
   * @param events where audit events are published
   * @param branding the platform's name, for who to ask for more
   */
  public DeviceLimits(
      DeviceLimitRows rows,
      DeviceProperties properties,
      ApplicationEventPublisher events,
      Branding branding) {
    this.rows = rows;
    this.properties = properties;
    this.events = events;
    this.branding = branding;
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
   * until the caller's transaction ends. A program that brings orders from outside takes no place
   * in the limit, and a location has one of each kind, so no order is read twice (KAN-433).
   *
   * @param locationId the location
   * @param kind what the new device is for
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location, {@link IdentityErrorCode#DEVICE_LIMIT_REACHED} when it is full, or {@link
   *     IdentityErrorCode#PROGRAM_ALREADY_PAIRED} when it has a program of that kind
   */
  @Transactional
  public void requireRoom(UUID locationId, DeviceKind kind) {
    DeviceAllowance now = readLocked(locationId);
    if (kind.isProgram()) {
      requireNoProgram(locationId, kind);
      return;
    }
    if (!now.hasRoom()) {
      throw new DomainException(
          IdentityErrorCode.DEVICE_LIMIT_REACHED,
          ("This location has %d paired devices, and its limit is %d. "
                  + "Unpair one, or ask %s for more.")
              .formatted(now.paired(), now.limit(), branding.name()));
    }
  }

  private void requireNoProgram(UUID locationId, DeviceKind kind) {
    if (rows.hasProgram(locationId, kind)) {
      throw new DomainException(
          IdentityErrorCode.PROGRAM_ALREADY_PAIRED,
          "This location has this kind of link paired already. Unpair it first.");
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

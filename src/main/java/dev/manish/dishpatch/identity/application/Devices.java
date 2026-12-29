package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Device;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tills and kitchen screens paired to a location (KAN-362). A manager signs in on the device once
 * and pairs it; from then on the device signs in as itself, so it stays on however long it runs and
 * whoever leaves. It exchanges its credential for access tokens as short-lived as a person's.
 *
 * <p>The credential doesn't change at each use, unlike a refresh token: a till that lost the answer
 * to one request would otherwise lock itself out in the middle of service.
 */
public class Devices {

  /** Audit action when someone pairs a device. */
  static final String PAIRED = "DEVICE_PAIRED";

  /** Audit action when someone unpairs a device. */
  static final String UNPAIRED = "DEVICE_UNPAIRED";

  private static final String TARGET_TYPE = "device";
  private static final Sort BY_NAME = Sort.by("name", "id");

  private static final String LOCATION_OPEN =
      """
      SELECT EXISTS (SELECT 1 FROM locations
       WHERE tenant_id = :tenantId AND id = :id AND archived_at IS NULL)
      """;

  private final DeviceRepository devices;
  private final UserRepository users;
  private final TenantJdbc jdbc;
  private final AccessTokenIssuer accessTokens;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param devices the device table
   * @param users reads who pairs a device
   * @param jdbc checks that a location exists, since this module may not read the location module
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @param clock the time devices are seen and unpaired
   */
  public Devices(
      DeviceRepository devices,
      UserRepository users,
      TenantJdbc jdbc,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events,
      Clock clock) {
    this.devices = devices;
    this.users = users;
    this.jdbc = jdbc;
    this.accessTokens = accessTokens;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Pairs a device to a location.
   *
   * @param locationId the location
   * @param name what the restaurant calls the device
   * @param kind what it is for
   * @param pairedBy the manager or owner who pairs it
   * @return the device and its credential, which is shown this once
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location or user
   */
  @Transactional
  public Pairing pair(UUID locationId, String name, DeviceKind kind, UUID pairedBy) {
    requireLocation(locationId);
    User person =
        users
            .findById(pairedBy)
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such user"));
    String credential = OpaqueTokens.generate();
    Device device =
        devices.saveAndFlush(
            new Device(locationId, name.strip(), kind, OpaqueTokens.hash(credential), person));
    audit(PAIRED, device);
    return new Pairing(device, credential);
  }

  /**
   * Pages the devices paired to a location, by name.
   *
   * @param locationId the location
   * @param pageable the page; any sort is ignored
   * @return one page of devices
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location
   */
  @Transactional(readOnly = true)
  public Page<Device> at(UUID locationId, Pageable pageable) {
    requireLocation(locationId);
    return devices.findByLocationIdAndUnpairedAtIsNull(
        locationId, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), BY_NAME));
  }

  /**
   * Unpairs a device. Its next request is refused.
   *
   * @param locationId the location
   * @param deviceId the device
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the location has no such
   *     device paired
   */
  @Transactional
  public void unpair(UUID locationId, UUID deviceId) {
    Device device =
        devices
            .lockPaired(deviceId)
            .filter(found -> found.getLocationId().equals(locationId))
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such device"));
    device.unpair(clock.instant());
    audit(UNPAIRED, device);
  }

  /**
   * Exchanges a device's credential for an access token, and notes that the device was seen.
   *
   * @param credential the credential the device got when it was paired
   * @return the access token
   * @throws DomainException with {@link IdentityErrorCode#DEVICE_NOT_PAIRED} when the credential is
   *     unknown, the device was unpaired, or its location is archived
   */
  @Transactional
  public IssuedAccessToken signIn(String credential) {
    Device device =
        devices
            .findByCredentialHashAndUnpairedAtIsNull(OpaqueTokens.hash(credential))
            .filter(found -> isOpen(found.getLocationId()))
            .orElseThrow(Devices::notPaired);
    device.seen(clock.instant());
    return accessTokens.issueForDevice(
        device.getId(), TenantContext.require(), device.getLocationId(), device.getKind());
  }

  /**
   * A paired device, for the device itself.
   *
   * @param deviceId the device
   * @return the device
   * @throws DomainException with {@link IdentityErrorCode#DEVICE_NOT_PAIRED} when it was unpaired
   */
  @Transactional(readOnly = true)
  public Device paired(UUID deviceId) {
    return devices.findByIdAndUnpairedAtIsNull(deviceId).orElseThrow(Devices::notPaired);
  }

  private void requireLocation(UUID locationId) {
    if (!isOpen(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  private boolean isOpen(UUID locationId) {
    return Boolean.TRUE.equals(
        jdbc.sql(LOCATION_OPEN).param("id", locationId).query(Boolean.class).single());
  }

  private void audit(String action, Device device) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, null, TARGET_TYPE, device.getId().toString())
            .withDetail("%s, %s".formatted(device.getName(), device.getKind())));
  }

  /** The refusal for a device that is unknown or was unpaired. */
  static DomainException notPaired() {
    return new DomainException(
        IdentityErrorCode.DEVICE_NOT_PAIRED, "This device is not paired. Pair it again.");
  }

  /**
   * A new pairing. {@link #toString()} leaves the credential out, so it never reaches a log.
   *
   * @param device the device
   * @param credential the random value the device keeps
   */
  public record Pairing(Device device, String credential) {

    @Override
    public String toString() {
      return "Pairing[device=" + device.getId() + "]";
    }
  }
}

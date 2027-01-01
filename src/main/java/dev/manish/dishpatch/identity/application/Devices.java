package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.DevicePairingCodes;
import dev.manish.dishpatch.identity.PaidDevices;
import dev.manish.dishpatch.identity.domain.Device;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.DevicePairingCodeRows;
import dev.manish.dishpatch.identity.infrastructure.DevicePairingCodeRows.NewDevice;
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
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tills and kitchen screens paired to a location (KAN-362). A manager signs in on the device once
 * and pairs it, or makes a code in the admin and types it on the device (KAN-386); from then on the
 * device signs in as itself, so it stays on however long it runs and whoever leaves. It exchanges
 * its credential for access tokens as short-lived as a person's.
 *
 * <p>The credential doesn't change at each use, unlike a refresh token: a till that lost the answer
 * to one request would otherwise lock itself out in the middle of service.
 */
public class Devices implements DevicePairingCodes {

  /** Audit action when someone pairs a device. */
  static final String PAIRED = "DEVICE_PAIRED";

  /** Audit action when someone unpairs a device. */
  static final String UNPAIRED = "DEVICE_UNPAIRED";

  /** Audit action when someone makes a code that pairs a device. */
  static final String CODE_MADE = "DEVICE_PAIRING_CODE_MADE";

  /** How long a code works: long enough to walk to the kitchen with it. */
  static final Duration CODE_LIFETIME = Duration.ofMinutes(15);

  /**
   * Fifty random bits. A code is looked for among those of every restaurant, so it is long enough
   * that nobody finds one by trying, however many restaurants pair devices at once.
   */
  private static final int CODE_LENGTH = 10;

  private static final String TARGET_TYPE = "device";
  private static final Sort BY_NAME = Sort.by("name", "id");

  private static final String LOCATION_OPEN =
      """
      SELECT EXISTS (SELECT 1 FROM locations
       WHERE tenant_id = :tenantId AND id = :id AND archived_at IS NULL)
      """;

  private final DeviceRepository devices;
  private final DevicePairingCodeRows codes;
  private final DeviceLimits limits;
  private final PaidDevices paid;
  private final UserRepository users;
  private final TenantJdbc jdbc;
  private final AccessTokenIssuer accessTokens;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param devices the device table
   * @param codes the codes that pair a device
   * @param limits how many devices a location may have
   * @param paid whether a location has the till or the kitchen screen
   * @param users reads who pairs a device
   * @param jdbc checks that a location exists, since this module may not read the location module
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @param clock the time devices are seen and unpaired
   */
  public Devices(
      DeviceRepository devices,
      DevicePairingCodeRows codes,
      DeviceLimits limits,
      PaidDevices paid,
      UserRepository users,
      TenantJdbc jdbc,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events,
      Clock clock) {
    this.devices = devices;
    this.codes = codes;
    this.limits = limits;
    this.paid = paid;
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
   *     location or user, {@code EXTRA_NOT_ON} when the location does not have what the device is
   *     for (KAN-412), {@link IdentityErrorCode#DEVICE_LIMIT_REACHED} when it has as many devices
   *     as it may have, or {@link IdentityErrorCode#PROGRAM_ALREADY_PAIRED}
   */
  @Transactional
  public Pairing pair(UUID locationId, String name, DeviceKind kind, UUID pairedBy) {
    requireAllowed(locationId, kind);
    return save(new NewDevice(locationId, name.strip(), kind, pairedBy));
  }

  /**
   * Makes a code that pairs a device once, within {@link #CODE_LIFETIME}, for a device nobody
   * should type a password on. A location that is full gets none, so its manager learns it here and
   * not at the device; pairing checks it again.
   *
   * @param locationId the location
   * @param name what the restaurant calls the device
   * @param kind what it is for
   * @param madeBy the manager or owner who makes it
   * @return the code, which is shown this once
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location, {@code EXTRA_NOT_ON} when it does not have what the device is for, or {@link
   *     IdentityErrorCode#DEVICE_LIMIT_REACHED} when it is full
   */
  @Transactional
  public PairingCode makeCode(UUID locationId, String name, DeviceKind kind, UUID madeBy) {
    requireAllowed(locationId, kind);
    String code = TypedCodes.generate(CODE_LENGTH);
    NewDevice device = new NewDevice(locationId, name.strip(), kind, madeBy);
    Instant expiresAt = clock.instant().plus(CODE_LIFETIME);
    codes.insert(OpaqueTokens.hash(code), device, expiresAt);
    events.publishEvent(
        new AuditEvent(
                CODE_MADE, AuditEvent.Outcome.SUCCESS, null, "location", locationId.toString())
            .withDetail("%s, %s".formatted(device.name(), kind)));
    return new PairingCode(TypedCodes.shown(code), expiresAt);
  }

  /**
   * Pairs the device that a code was typed on. The code is used up, unless the location is full:
   * then it still works once there is room.
   *
   * @param typed the code as typed, with or without its dash, in any case
   * @return the device and its credential, which is shown this once
   * @throws DomainException with {@link IdentityErrorCode#INVALID_PAIRING_CODE} when the code is
   *     unknown, used or too old, or its location is archived, {@code EXTRA_NOT_ON} when the
   *     location no longer has what the device is for, or {@link
   *     IdentityErrorCode#DEVICE_LIMIT_REACHED} when it is full
   */
  @Transactional
  public Pairing pairWithCode(String typed) {
    NewDevice device =
        codes
            .take(OpaqueTokens.hash(TypedCodes.normalize(typed)), clock.instant())
            .filter(found -> isOpen(found.locationId()))
            .orElseThrow(Devices::invalidCode);
    requireAllowed(device.locationId(), device.kind());
    return save(device);
  }

  @Override
  @Transactional(readOnly = true)
  public UUID restaurantOf(String typed) {
    return codes
        .tenantOf(OpaqueTokens.hash(TypedCodes.normalize(typed)), clock.instant())
        .orElseThrow(Devices::invalidCode);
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
    audit(UNPAIRED, device, null);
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

  /** Saves a device whose location may have it, with a new credential. */
  private Pairing save(NewDevice wanted) {
    User person =
        users
            .findById(wanted.pairedBy())
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such user"));
    String credential = OpaqueTokens.generate();
    Device device =
        devices.saveAndFlush(
            new Device(
                wanted.locationId(),
                wanted.name(),
                wanted.kind(),
                OpaqueTokens.hash(credential),
                person));
    audit(PAIRED, device, wanted.pairedBy());
    return new Pairing(device, credential);
  }

  /** A location that has no till is not told that it has too many devices. */
  private void requireAllowed(UUID locationId, DeviceKind kind) {
    limits.at(locationId);
    paid.requireOn(locationId, kind);
    limits.requireRoom(locationId, kind);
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

  private void audit(String action, Device device, @Nullable UUID actorId) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, actorId, TARGET_TYPE, device.getId().toString())
            .withDetail("%s, %s".formatted(device.getName(), device.getKind())));
  }

  private static DomainException invalidCode() {
    return new DomainException(
        IdentityErrorCode.INVALID_PAIRING_CODE,
        "This code is wrong, too old or was used already. Make a new one.");
  }

  /** The refusal for a device that is unknown or was unpaired. */
  static DomainException notPaired() {
    return new DomainException(
        IdentityErrorCode.DEVICE_NOT_PAIRED, "This device is not paired. Pair it again.");
  }

  /**
   * A new code. {@link #toString()} leaves the code out, so it never reaches a log.
   *
   * @param code the code as shown to the person who types it
   * @param expiresAt when it stops working
   */
  public record PairingCode(String code, Instant expiresAt) {

    @Override
    public String toString() {
      return "PairingCode[expiresAt=" + expiresAt + "]";
    }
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

package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Device;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.StaffApproval;
import dev.manish.dishpatch.identity.domain.StaffPin;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.StaffApprovalRepository;
import dev.manish.dishpatch.identity.infrastructure.StaffPinRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Short PINs that staff enter on a paired till, to work there as themselves (KAN-363). A PIN works
 * only on a paired till of a location the person works at, and what it opens is a short list
 * ({@code DeviceAccessRules}), whatever the person's role.
 *
 * <p>The till asks for a PIN and no name, so a wrong one belongs to nobody. Wrong ones are counted
 * on the device: five within {@link #TRIES_WINDOW} lock PIN entry there until a manager unlocks it
 * from the admin. A right PIN in between doesn't start the count again, or someone could clear it
 * with their own PIN while guessing another.
 */
public class StaffPins implements StaffApprovals {

  /** How many wrong PINs lock a device. */
  static final int MAX_TRIES = 5;

  /** The time within which the wrong PINs count together. */
  static final Duration TRIES_WINDOW = Duration.ofMinutes(15);

  /** How long an approval can be used. */
  static final Duration APPROVAL_LENGTH = Duration.ofMinutes(5);

  private static final String DEVICE = "device";

  private final StaffPinRepository pins;
  private final StaffApprovalRepository approvals;
  private final DeviceRepository devices;
  private final UserRepository users;
  private final ManagedLocations managedLocations;
  private final PinHasher hasher;
  private final AccessTokenIssuer accessTokens;
  private final ApplicationEventPublisher events;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param pins the PIN table
   * @param approvals the approval table
   * @param devices the device table
   * @param users the user table
   * @param managedLocations where each person works
   * @param hasher hashes PINs
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @param transactions saves a PIN, and saves it again after losing a race for the first one
   * @param clock the time of each step
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  StaffPins(
      StaffPinRepository pins,
      StaffApprovalRepository approvals,
      DeviceRepository devices,
      UserRepository users,
      ManagedLocations managedLocations,
      PinHasher hasher,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events,
      TransactionOperations transactions,
      Clock clock) {
    this.pins = pins;
    this.approvals = approvals;
    this.devices = devices;
    this.users = users;
    this.managedLocations = managedLocations;
    this.hasher = hasher;
    this.accessTokens = accessTokens;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Chooses a person's PIN, in place of any earlier one.
   *
   * @param userId the signed-in staff member
   * @param pin four to six digits
   * @throws DomainException with {@link IdentityErrorCode#PIN_NOT_ACCEPTED} when it is easy to
   *     guess or another person's. The answer doesn't say which, so it can't be used to look for
   *     other people's PINs
   */
  public void choose(UUID userId, String pin) {
    savingPin(() -> {
      save(userId, pin, "STAFF_PIN_CHOSEN");
      return userId;
    });
  }

  /**
   * Runs work that saves a PIN in a transaction, and once more when it lost the race for the
   * restaurant's first one.
   *
   * @param <T> what the work returns
   * @param work calls {@link #set}
   * @return what the work returned
   */
  <T> T savingPin(Supplier<T> work) {
    try {
      return transactions.execute(status -> work.get());
    } catch (DataIntegrityViolationException e) {
      if (!UniqueConstraints.violates(e, "uq_staff_sign_in_settings_tenant_id")) {
        throw e;
      }
      // Someone else's first PIN made the restaurant's key at the same moment. It is there now.
      return transactions.execute(status -> work.get());
    }
  }

  /**
   * Sets another person's PIN, inside {@link #savingPin} (KAN-495). The caller checked that it is
   * theirs to set.
   *
   * @param userId whose PIN
   * @param pin four to six digits
   * @throws DomainException as {@link #choose}
   */
  void set(UUID userId, String pin) {
    save(userId, pin, "STAFF_PIN_SET");
  }

  /** Whether a person has a PIN. */
  boolean has(UUID userId) {
    return pins.findByUserId(userId).isPresent();
  }

  private void save(UUID userId, String pin, String action) {
    // The lock makes a PIN that is sent twice wait for itself.
    User user =
        users
            .lockById(userId)
            .flatMap(users::findById)
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such user"));
    String hash = hasher.hash(pin);
    Optional<StaffPin> mine = pins.findByUserId(userId);
    boolean taken =
        pins.findByPinHash(hash).filter(found -> !found.getUser().equals(user)).isPresent();
    if (taken || isEasyToGuess(pin)) {
      throw notAccepted();
    }
    Instant now = clock.instant();
    StaffPin chosen = mine.orElseGet(() -> new StaffPin(user, hash, now));
    chosen.change(hash, now);
    UniqueConstraints.save(
        () -> pins.saveAndFlush(chosen),
        "uq_staff_pins_tenant_id_pin_hash",
        StaffPins::notAccepted);
    events.publishEvent(AuditEvent.onUser(action, userId));
  }

  /**
   * Signs a person in on a paired till with their PIN.
   *
   * @param deviceId the till
   * @param pin the digits
   * @return the person, and a token that works for them at the till's location
   * @throws DomainException with {@link IdentityErrorCode#WRONG_PIN}, {@link
   *     IdentityErrorCode#PIN_ENTRY_LOCKED} or {@link IdentityErrorCode#DEVICE_NOT_PAIRED}
   */
  // A wrong PIN is counted although the caller gets an error.
  @Transactional(noRollbackFor = DomainException.class)
  public PinSignIn signIn(UUID deviceId, String pin) {
    Device device = lock(deviceId);
    User person = whoEntered(device, pin);
    Role role = person.getStaffRole().orElseThrow();
    events.publishEvent(
        new AuditEvent(
            "PIN_SIGN_IN_SUCCEEDED",
            AuditEvent.Outcome.SUCCESS,
            person.getId(),
            DEVICE,
            deviceId.toString()));
    IssuedAccessToken token =
        accessTokens.issueForStaffOnDevice(
            person.getId(),
            TenantContext.require(),
            role.name(),
            person.getTokenVersion(),
            device.getId(),
            device.getLocationId());
    return new PinSignIn(token, new Person(person.getId(), person.getName(), role));
  }

  /**
   * Gives a person leave to do one thing once, with a manager's or an owner's PIN.
   *
   * @param request what is approved, for whom and on which till
   * @param pin the manager's digits
   * @return the approval, which {@link #use} takes within {@link #APPROVAL_LENGTH}
   * @throws DomainException as {@link #signIn}, or with {@link
   *     IdentityErrorCode#APPROVAL_NEEDS_MANAGER} when the PIN is another staff member's
   */
  @Transactional(noRollbackFor = DomainException.class)
  public StaffApproval approve(StaffApproval.Request request, String pin) {
    User manager = whoEntered(lock(request.deviceId()), pin);
    if (!manager.getStaffRole().orElseThrow().covers(Role.MANAGER)) {
      throw new DomainException(
          IdentityErrorCode.APPROVAL_NEEDS_MANAGER, "Ask a manager or an owner to enter their PIN");
    }
    StaffApproval approval =
        approvals.saveAndFlush(
            new StaffApproval(request, manager.getId(), clock.instant().plus(APPROVAL_LENGTH)));
    events.publishEvent(
        new AuditEvent(
                "ACTION_APPROVED",
                AuditEvent.Outcome.SUCCESS,
                manager.getId(),
                "user",
                request.requestedBy().toString())
            .withDetail(request.describe()));
    return approval;
  }

  @Override
  @Transactional
  public UUID use(
      UUID approvalId,
      ApprovedAction action,
      Optional<UUID> orderId,
      Optional<BigDecimal> amount,
      UUID requestedBy,
      UUID locationId) {
    return approvals
        .findById(approvalId)
        .filter(approval -> isAt(locationId, approval.getDeviceId()))
        .filter(approval -> approval.use(action, orderId, amount, requestedBy, clock.instant()))
        .map(StaffApproval::getApprovedBy)
        .orElseThrow(() ->
            new DomainException(
                IdentityErrorCode.APPROVAL_NOT_VALID,
                "That approval was used, is too old or is for something else. Ask again."));
  }

  /**
   * Lets people enter PINs on a device again, after wrong ones locked it.
   *
   * @param locationId the location
   * @param deviceId the device
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the location has no such
   *     device paired
   */
  @Transactional
  public void unlock(UUID locationId, UUID deviceId) {
    Device device =
        devices
            .lockPaired(deviceId)
            .filter(found -> found.getLocationId().equals(locationId))
            .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such device"));
    if (device.getPinLockedAt().isPresent()) {
      device.unlockPins();
      events.publishEvent(onDevice("DEVICE_PINS_UNLOCKED", device));
    }
  }

  /**
   * Who can enter a PIN on a till, so that it can go on without a connection. The PINs' hashes are
   * not among it: a till keeps its own check of each PIN that worked on it, and drops it when the
   * person is no longer listed or their PIN changed since.
   *
   * @param deviceId the till
   * @return the people, by name
   */
  @Transactional(readOnly = true)
  public List<PinHolder> holders(UUID deviceId) {
    UUID location =
        devices
            .findByIdAndUnpairedAtIsNull(deviceId)
            .orElseThrow(Devices::notPaired)
            .getLocationId();
    return pins.findForLocation(location).stream()
        .map(pin ->
            new PinHolder(
                new Person(
                    pin.getUser().getId(),
                    pin.getUser().getName(),
                    pin.getUser().getStaffRole().orElseThrow()),
                pin.getChangedAt()))
        .toList();
  }

  /**
   * Encrypts the current tenant's PIN key with the primary encryption key, after a key rotation.
   *
   * @return how many keys moved, 0 or 1
   */
  @Transactional
  public int moveToPrimaryKey() {
    return hasher.moveToPrimaryKey();
  }

  private boolean isAt(UUID locationId, UUID deviceId) {
    return devices
        .findByIdAndUnpairedAtIsNull(deviceId)
        .filter(device -> device.getLocationId().equals(locationId))
        .isPresent();
  }

  private Device lock(UUID deviceId) {
    return devices.lockPaired(deviceId).orElseThrow(Devices::notPaired);
  }

  private User whoEntered(Device device, String pin) {
    if (device.getPinLockedAt().isPresent()) {
      throw locked();
    }
    return hasher
        .hashIfUsed(pin)
        .flatMap(pins::findByPinHash)
        .map(StaffPin::getUser)
        .filter(person -> mayWorkAt(person, device.getLocationId()))
        .orElseThrow(() -> wrongPin(device));
  }

  private boolean mayWorkAt(User person, UUID locationId) {
    return person.getStatus() == UserStatus.ACTIVE
        && person
            .getStaffRole()
            .filter(role ->
                role == Role.OWNER || managedLocations.of(person.getId()).contains(locationId))
            .isPresent();
  }

  private DomainException wrongPin(Device device) {
    int left = device.countWrongPin(clock.instant(), TRIES_WINDOW, MAX_TRIES);
    events.publishEvent(
        new AuditEvent(
            left > 0 ? "PIN_SIGN_IN_FAILED" : "DEVICE_PINS_LOCKED",
            left > 0 ? AuditEvent.Outcome.FAILURE : AuditEvent.Outcome.SUCCESS,
            null,
            DEVICE,
            device.getId().toString()));
    return left > 0
        ? new DomainException(
            IdentityErrorCode.WRONG_PIN,
            left == 1 ? "Wrong PIN. 1 try left." : "Wrong PIN. %d tries left.".formatted(left))
        : locked();
  }

  private static AuditEvent onDevice(String action, Device device) {
    return new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, DEVICE, device.getId().toString())
        .withDetail(device.getName());
  }

  /** All the same digit, or a run up or down such as 1234 or 9876. */
  static boolean isEasyToGuess(String pin) {
    int step = pin.charAt(1) - pin.charAt(0);
    return Math.abs(step) <= 1
        && IntStream.range(1, pin.length())
            .allMatch(i -> pin.charAt(i) - pin.charAt(i - 1) == step);
  }

  private static DomainException notAccepted() {
    return new DomainException(IdentityErrorCode.PIN_NOT_ACCEPTED, "Choose a different PIN.");
  }

  private static DomainException locked() {
    return new DomainException(
        IdentityErrorCode.PIN_ENTRY_LOCKED, "Locked after too many wrong PINs. Ask a manager.");
  }

  /**
   * Someone who works on a till.
   *
   * @param id the user
   * @param name the name people read
   * @param role their staff role
   */
  public record Person(UUID id, String name, Role role) {}

  /**
   * Someone who can enter a PIN on a till.
   *
   * @param person who
   * @param pinChangedAt when they last chose their PIN
   */
  public record PinHolder(Person person, Instant pinChangedAt) {}

  /**
   * A sign-in with a PIN.
   *
   * @param token the access token
   * @param person who signed in
   */
  public record PinSignIn(IssuedAccessToken token, Person person) {}
}

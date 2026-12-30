package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * A cloud printer at one of the tenant's locations. Staff add it by the CPU id on its self-test
 * page; the printer's own messages keep its last-seen time and status current, so whether it is
 * online is worked out from those, never stored.
 */
@Entity
@Table(name = "printers")
public class Printer extends TenantOwnedEntity {

  /** The printer reads jobs from this prefix followed by its CPU id. */
  static final String COMMAND_TOPIC_PREFIX = "Prn";

  /**
   * Letters, digits, hyphens and underscores: safe in an MQTT topic and an ACL pattern. It may not
   * start with the command topic prefix, which {@link #cpuIdOf} strips from reported ids.
   */
  public static final String CPU_ID_PATTERN = "(?!Prn)[A-Za-z0-9_-]{1,64}";

  /** The longest name. */
  public static final int MAX_NAME_LENGTH = 100;

  private static final Pattern CPU_ID = Pattern.compile(CPU_ID_PATTERN);

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private String cpuId;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private PrinterRole role;

  // The three status columns are written only by the printers' messages, in plain SQL.
  @Column(insertable = false, updatable = false)
  private Instant lastSeenAt;

  @Column(insertable = false, updatable = false)
  private String lastState;

  @Column(insertable = false, updatable = false)
  private boolean signedOff;

  // KAN-269: set once someone types in the code the printer printed. Until then the printer gets
  // no jobs and no status, so its row says nothing about whether the printer exists.
  private Instant claimedAt;

  private String claimCodeHash;

  private Instant claimCodeExpiresAt;

  private int claimAttempts;

  // The location's own broker that the claim or the waiting code belongs to; null for the
  // platform's. A code proves something only on the broker it was printed through.
  private UUID claimBrokerId;

  // The till whose cash drawer is plugged into this printer; null for none.
  private UUID drawerDeviceId;

  /** Wrong codes allowed for one printed code before it stops working. */
  public static final int MAX_CLAIM_ATTEMPTS = 5;

  /** For Hibernate, which creates instances when it loads rows. */
  protected Printer() {}

  /**
   * A printer that has not been heard from yet. The details are checked here rather than by request
   * validation, so a caller who may not add printers is refused before its input is read.
   *
   * @param locationId the location it serves
   * @param cpuId the CPU id from its self-test page
   * @param name what staff call it, such as "Kitchen"; surrounding spaces are dropped
   * @param role what it prints
   * @throws DomainException {@code VALIDATION_FAILED} when a detail is missing or malformed
   */
  public Printer(UUID locationId, String cpuId, String name, PrinterRole role) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    if (cpuId == null || !CPU_ID.matcher(cpuId).matches()) {
      throw invalid(
          "cpuId must be 1 to 64 letters, digits, hyphens or underscores, not starting with Prn.");
    }
    String stripped = name == null ? "" : name.strip();
    if (stripped.isEmpty() || stripped.length() > MAX_NAME_LENGTH) {
      throw invalid("name must be 1 to %d characters.".formatted(MAX_NAME_LENGTH));
    }
    if (role == null) {
      throw invalid("role is required.");
    }
    this.cpuId = cpuId;
    this.name = stripped;
    this.role = role;
  }

  private static DomainException invalid(String detail) {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, detail);
  }

  /**
   * The CPU id a printer's message names. The manual has printers report their CPU id, and the
   * legacy backend expected the command topic, so both are accepted.
   *
   * @param reportedId the id inside the square brackets of a printer message
   * @return the CPU id
   */
  public static String cpuIdOf(String reportedId) {
    return reportedId.startsWith(COMMAND_TOPIC_PREFIX)
        ? reportedId.substring(COMMAND_TOPIC_PREFIX.length())
        : reportedId;
  }

  /**
   * The location the printer serves.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The CPU id from the printer's self-test page.
   *
   * @return the CPU id
   */
  public String getCpuId() {
    return cpuId;
  }

  /**
   * The topic print jobs are published to.
   *
   * @return {@code Prn} followed by the CPU id
   */
  public String commandTopic() {
    return COMMAND_TOPIC_PREFIX + cpuId;
  }

  /**
   * What staff call the printer.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * What the printer prints.
   *
   * @return the role
   */
  public PrinterRole getRole() {
    return role;
  }

  /**
   * The till whose cash drawer is plugged into the printer (KAN-377).
   *
   * @return the paired till, or empty when no drawer is
   */
  public Optional<UUID> getDrawerDeviceId() {
    return Optional.ofNullable(drawerDeviceId);
  }

  /**
   * Says whose cash drawer is plugged into the printer.
   *
   * @param deviceId the paired till, or null for none
   */
  public void connectDrawer(UUID deviceId) {
    this.drawerDeviceId = deviceId;
  }

  /**
   * When the printer last sent a message.
   *
   * @return the time, or empty if it never has
   */
  public Optional<Instant> getLastSeenAt() {
    return Optional.ofNullable(lastSeenAt);
  }

  /**
   * Whether someone at the printer has typed in the code it printed (KAN-269). Only claimed
   * printers get jobs and report their status.
   *
   * @return whether the printer is claimed
   */
  public boolean isClaimed() {
    return claimedAt != null;
  }

  /**
   * The location's own broker that the claim, or the code waiting to be typed in, belongs to.
   *
   * @return the broker's id, or empty for the platform's
   */
  public Optional<UUID> getClaimBrokerId() {
    return Optional.ofNullable(claimBrokerId);
  }

  /**
   * Starts a new claim code that is printed through the platform's broker, replacing any earlier
   * one and its wrong tries. Only the code's hash is kept; the code itself goes to the printer and
   * nowhere else.
   *
   * @param codeHash the code the printer is about to print, hashed with the application's password
   *     encoder, a slow salted hash, so a copy of the table can't be searched for an 8-digit code
   * @param expiresAt when the code stops working
   * @throws IllegalStateException when the printer is already claimed
   */
  public void startClaim(String codeHash, Instant expiresAt) {
    if (isClaimed()) {
      throw new IllegalStateException("Printer is already claimed");
    }
    this.claimCodeHash = Objects.requireNonNull(codeHash, "codeHash");
    this.claimCodeExpiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    this.claimAttempts = 0;
    this.claimBrokerId = null;
  }

  /**
   * Starts a new claim code as {@link #startClaim} does, for one printed through the location's own
   * broker (KAN-210). The claim it leads to counts only there.
   *
   * @param ownBrokerId the location's own broker
   * @param codeHash the hashed code
   * @param expiresAt when the code stops working
   * @throws IllegalStateException when the printer is already claimed
   */
  public void startClaimOnOwnBroker(UUID ownBrokerId, String codeHash, Instant expiresAt) {
    startClaim(codeHash, expiresAt);
    this.claimBrokerId = Objects.requireNonNull(ownBrokerId, "ownBrokerId");
  }

  /**
   * Claims the printer if the code is its current one, unexpired and not used up. A wrong code
   * counts against the code; after {@link #MAX_CLAIM_ATTEMPTS} wrong codes it stops working and a
   * new one has to be printed.
   *
   * @param codeMatches whether the code typed in matches a stored hash, as the password encoder
   *     checks it
   * @param now the current time
   * @return whether the printer is now claimed
   */
  public boolean claim(Predicate<String> codeMatches, Instant now) {
    if (isClaimed() || claimCodeHash == null) {
      return false;
    }
    boolean current = !now.isAfter(claimCodeExpiresAt);
    if (current && codeMatches.test(claimCodeHash)) {
      claimedAt = now;
      clearClaimCode();
      return true;
    }
    claimAttempts++;
    if (!current || claimAttempts >= MAX_CLAIM_ATTEMPTS) {
      clearClaimCode();
      claimBrokerId = null;
    }
    return false;
  }

  private void clearClaimCode() {
    claimCodeHash = null;
    claimCodeExpiresAt = null;
    claimAttempts = 0;
  }

  /**
   * The status from the printer's last message.
   *
   * @return the decoded status, {@link PrinterState#UNKNOWN} if it sent none
   */
  public PrinterState state() {
    return lastState == null ? PrinterState.UNKNOWN : PrinterState.decode(lastState);
  }

  /**
   * Whether the printer is online: heard from within the threshold, and not signed off since.
   *
   * @param now the current time
   * @param offlineAfter how long a printer may stay silent before it counts as offline
   * @return whether it is online
   */
  public boolean isOnline(Instant now, Duration offlineAfter) {
    return !signedOff && lastSeenAt != null && !lastSeenAt.plus(offlineAfter).isBefore(now);
  }
}

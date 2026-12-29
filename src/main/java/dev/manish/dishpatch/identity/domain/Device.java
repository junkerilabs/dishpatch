package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import dev.manish.dishpatch.shared.security.DeviceKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A till or a kitchen screen paired to one location (KAN-362). It holds a random credential, stored
 * here only as its SHA-256 hash, and stays paired until someone unpairs it.
 */
@Entity
@Table(name = "devices")
public class Device extends TenantOwnedEntity {

  /** The longest name. */
  public static final int MAX_NAME = 60;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private DeviceKind kind;

  /** Read by queries only. */
  @SuppressWarnings("UnusedVariable")
  @Column(nullable = false, updatable = false)
  private String credentialHash;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "paired_by", nullable = false, updatable = false)
  private User pairedBy;

  private Instant lastSeenAt;

  /** Read by queries only. */
  @SuppressWarnings("UnusedVariable")
  private Instant unpairedAt;

  @Column(nullable = false)
  private int wrongPins;

  private Instant firstWrongPinAt;

  private Instant pinLockedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected Device() {}

  /**
   * A newly paired device.
   *
   * @param locationId the location it is paired to
   * @param name what the restaurant calls it
   * @param kind what it is for
   * @param credentialHash the SHA-256 hash of its credential, as 64 lower-case hex digits
   * @param pairedBy the manager or owner who paired it
   */
  public Device(
      UUID locationId, String name, DeviceKind kind, String credentialHash, User pairedBy) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.name = Objects.requireNonNull(name, "name");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.credentialHash = Objects.requireNonNull(credentialHash, "credentialHash");
    this.pairedBy = Objects.requireNonNull(pairedBy, "pairedBy");
  }

  /**
   * The location it is paired to.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * What the restaurant calls it.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * What it is for.
   *
   * @return the kind
   */
  public DeviceKind getKind() {
    return kind;
  }

  /**
   * Who paired it.
   *
   * @return the manager or owner
   */
  public User getPairedBy() {
    return pairedBy;
  }

  /**
   * When it last asked for an access token, which a device that is on does every few minutes.
   *
   * @return the time, or empty when it never did
   */
  public Optional<Instant> getLastSeenAt() {
    return Optional.ofNullable(lastSeenAt);
  }

  /**
   * Notes that the device asked for an access token.
   *
   * @param when the time
   */
  public void seen(Instant when) {
    lastSeenAt = Objects.requireNonNull(when, "when");
  }

  /**
   * Counts a wrong PIN entered on the device, and locks PIN entry at the last allowed one
   * (KAN-363).
   *
   * @param when the time
   * @param window how long wrong PINs count together
   * @param maxTries how many lock the device
   * @return how many tries are left, 0 once it is locked
   */
  public int countWrongPin(Instant when, Duration window, int maxTries) {
    if (firstWrongPinAt == null || !when.isBefore(firstWrongPinAt.plus(window))) {
      firstWrongPinAt = when;
      wrongPins = 0;
    }
    wrongPins++;
    if (wrongPins >= maxTries) {
      pinLockedAt = when;
    }
    return Math.max(0, maxTries - wrongPins);
  }

  /**
   * When wrong PINs locked PIN entry on the device.
   *
   * @return the time, or empty while people can enter PINs
   */
  public Optional<Instant> getPinLockedAt() {
    return Optional.ofNullable(pinLockedAt);
  }

  /** Lets people enter PINs again. */
  public void unlockPins() {
    pinLockedAt = null;
    firstWrongPinAt = null;
    wrongPins = 0;
  }

  /**
   * Stops the device's credential and tokens for good. To use the device again, pair it again.
   *
   * @param when the time
   */
  public void unpair(Instant when) {
    unpairedAt = Objects.requireNonNull(when, "when");
  }
}

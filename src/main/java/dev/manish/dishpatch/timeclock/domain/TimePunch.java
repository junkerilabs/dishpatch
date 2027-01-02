package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What a person pressed at a till's time clock, as it was pressed. It never changes. */
@Entity
@Table(name = "time_punches")
public class TimePunch extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID timeEntryId;

  /** Read by queries only. */
  @SuppressWarnings("UnusedVariable")
  @Column(nullable = false, updatable = false)
  private UUID tillPunchId;

  @Column(nullable = false, updatable = false)
  private UUID deviceId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PunchKind kind;

  @Column(nullable = false, updatable = false)
  private Instant punchedAt;

  @Column(nullable = false, updatable = false)
  private Instant receivedAt;

  @Column(nullable = false, updatable = false)
  private boolean offline;

  @Column(nullable = false, updatable = false)
  private boolean matched;

  @Column(updatable = false)
  private BigDecimal cashTips;

  /** For Hibernate, which creates instances when it loads rows. */
  protected TimePunch() {}

  /**
   * Something pressed.
   *
   * @param timeEntryId the shift it belongs to
   * @param pressed what, when and on which till
   * @param matched whether it changed the shift; false when it fits nothing there
   */
  public TimePunch(UUID timeEntryId, Pressed pressed, boolean matched) {
    this.timeEntryId = Objects.requireNonNull(timeEntryId, "timeEntryId");
    this.tillPunchId = pressed.tillPunchId();
    this.deviceId = pressed.deviceId();
    this.kind = pressed.kind();
    this.punchedAt = pressed.at();
    this.receivedAt = pressed.receivedAt();
    this.offline = pressed.offline();
    this.matched = matched;
    this.cashTips = pressed.cashTips();
  }

  /**
   * The shift it belongs to.
   *
   * @return the time entry's id
   */
  public UUID getTimeEntryId() {
    return timeEntryId;
  }

  /**
   * The till it was pressed on.
   *
   * @return the device's id
   */
  public UUID getDeviceId() {
    return deviceId;
  }

  /**
   * What was pressed.
   *
   * @return the kind
   */
  public PunchKind getKind() {
    return kind;
  }

  /**
   * When it was pressed.
   *
   * @return the time
   */
  public Instant getPunchedAt() {
    return punchedAt;
  }

  /**
   * When the till sent it.
   *
   * @return the time
   */
  public Instant getReceivedAt() {
    return receivedAt;
  }

  /**
   * Whether the till kept it while it had no connection, and so gives the time and the person.
   *
   * @return true for such a one
   */
  public boolean isOffline() {
    return offline;
  }

  /**
   * Whether it changed the shift.
   *
   * @return false when it fits nothing there
   */
  public boolean isMatched() {
    return matched;
  }

  /**
   * The cash tips that the person declared with it.
   *
   * @return the amount, or empty when they said none
   */
  public Optional<BigDecimal> getCashTips() {
    return Optional.ofNullable(cashTips);
  }

  /**
   * Something pressed at a till.
   *
   * @param tillPunchId the till's own id for it, the same each time it is sent
   * @param deviceId the till
   * @param kind what
   * @param at when
   * @param receivedAt when the till sent it
   * @param offline whether the till kept it while it had no connection
   * @param cashTips the cash tips that somebody declares who clocks out, or null
   */
  public record Pressed(
      UUID tillPunchId,
      UUID deviceId,
      PunchKind kind,
      Instant at,
      Instant receivedAt,
      boolean offline,
      @Nullable BigDecimal cashTips) {

    /** Checks the parts are present. */
    public Pressed {
      Objects.requireNonNull(tillPunchId, "tillPunchId");
      Objects.requireNonNull(deviceId, "deviceId");
      Objects.requireNonNull(kind, "kind");
      Objects.requireNonNull(at, "at");
      Objects.requireNonNull(receivedAt, "receivedAt");
    }
  }
}

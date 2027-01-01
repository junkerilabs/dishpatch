package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A correction of a shift: the times before and after, who made it and why. It never changes, so
 * what a till recorded can always be read.
 */
@Entity
@Table(name = "time_entry_changes")
public class TimeEntryChange extends TenantOwnedEntity {

  /** The longest reason. */
  public static final int MAX_REASON = 200;

  @Column(nullable = false, updatable = false)
  private UUID timeEntryId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Kind kind;

  @Column(nullable = false, updatable = false)
  private UUID changedBy;

  @Column(nullable = false, updatable = false)
  private Instant changedAt;

  @Column(nullable = false, updatable = false)
  private String reason;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(updatable = false)
  private ShiftTimes timesBefore;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(updatable = false)
  private ShiftTimes timesAfter;

  /** For Hibernate, which creates instances when it loads rows. */
  protected TimeEntryChange() {}

  /**
   * A correction.
   *
   * @param timeEntryId the shift
   * @param by who, when and why
   * @param before the times before, or null for a shift that was added
   * @param after the times from now on, or null for one that was removed
   */
  public TimeEntryChange(
      UUID timeEntryId, By by, @Nullable ShiftTimes before, @Nullable ShiftTimes after) {
    this.timeEntryId = Objects.requireNonNull(timeEntryId, "timeEntryId");
    this.changedBy = by.userId();
    this.changedAt = by.at();
    this.reason = by.reason();
    this.timesBefore = before;
    this.timesAfter = after;
    if (before == null) {
      this.kind = Kind.ADDED;
    } else {
      this.kind = after == null ? Kind.REMOVED : Kind.CHANGED;
    }
  }

  /**
   * The shift.
   *
   * @return the time entry's id
   */
  public UUID getTimeEntryId() {
    return timeEntryId;
  }

  /**
   * What was done.
   *
   * @return the kind
   */
  public Kind getKind() {
    return kind;
  }

  /**
   * Who did it.
   *
   * @return the user id
   */
  public UUID getChangedBy() {
    return changedBy;
  }

  /**
   * When.
   *
   * @return the time
   */
  public Instant getChangedAt() {
    return changedAt;
  }

  /**
   * Why.
   *
   * @return the reason
   */
  public String getReason() {
    return reason;
  }

  /**
   * The times before.
   *
   * @return the times, or empty for a shift that was added
   */
  public Optional<ShiftTimes> getTimesBefore() {
    return Optional.ofNullable(timesBefore);
  }

  /**
   * The times after.
   *
   * @return the times, or empty for a shift that was removed
   */
  public Optional<ShiftTimes> getTimesAfter() {
    return Optional.ofNullable(timesAfter);
  }

  /**
   * Who corrects a shift.
   *
   * @param userId the manager or owner
   * @param at when
   * @param reason why, in their words
   */
  public record By(UUID userId, Instant at, String reason) {

    /** Checks the parts are present. */
    public By {
      Objects.requireNonNull(userId, "userId");
      Objects.requireNonNull(at, "at");
      Objects.requireNonNull(reason, "reason");
    }
  }

  /** What a manager did to a shift. */
  public enum Kind {
    /** Added one that nobody clocked. */
    ADDED,
    /** Changed its times. */
    CHANGED,
    /** Took it off the time sheet. */
    REMOVED
  }
}

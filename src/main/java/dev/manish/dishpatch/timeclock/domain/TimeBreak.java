package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes.BreakTimes;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/** A break in a shift. */
@Entity
@Table(name = "time_breaks")
class TimeBreak extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private boolean paid;

  @Column(nullable = false, updatable = false)
  private Instant startedAt;

  private Instant endedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected TimeBreak() {}

  TimeBreak(BreakTimes times) {
    this.paid = times.paid();
    this.startedAt = Objects.requireNonNull(times.startedAt(), "startedAt");
    this.endedAt = times.endedAt();
  }

  BreakTimes times() {
    return new BreakTimes(paid, startedAt, endedAt);
  }

  boolean isOn() {
    return endedAt == null;
  }

  boolean startedBy(Instant when) {
    return !startedAt.isAfter(when);
  }

  void end(Instant when) {
    endedAt = when.isBefore(startedAt) ? startedAt : when;
  }
}

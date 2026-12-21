package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.DayOfWeek;
import java.time.LocalTime;

/**
 * One row of a location's weekly hours. Created and removed only through {@link Location}, which
 * replaces the whole week at once.
 */
@Entity
@Table(name = "location_hours")
public class WeeklyHours extends TenantOwnedEntity {

  // Owns the location_id column for Hibernate; the domain reads hours through Location. Eager,
  // because Hibernate refuses a lazy to-one to a @SoftDelete entity (it fails at startup once the
  // binding order reaches it); rows load with their Location, which is already in the session.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(optional = false)
  @JoinColumn(name = "location_id", nullable = false, updatable = false)
  private Location location;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private DayOfWeek dayOfWeek;

  @Column(nullable = false, updatable = false)
  private LocalTime opensAt;

  @Column(nullable = false, updatable = false)
  private LocalTime closesAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected WeeklyHours() {}

  /**
   * A row for one window of a location's week; only {@link Location#replaceWeeklyHours} creates it.
   *
   * @param location the location
   * @param window the window
   */
  WeeklyHours(Location location, OpeningWindow window) {
    this.location = location;
    this.dayOfWeek = window.day();
    this.opensAt = window.opensAt();
    this.closesAt = window.closesAt();
  }

  /**
   * The window this row holds.
   *
   * @return the day and times
   */
  public OpeningWindow window() {
    return new OpeningWindow(dayOfWeek, opensAt, closesAt);
  }
}

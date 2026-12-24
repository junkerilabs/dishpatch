package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private DayOfWeek dayOfWeek;

  @Column(nullable = false, updatable = false)
  private LocalTime opensAt;

  @Column(nullable = false)
  private LocalTime closesAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected WeeklyHours() {}

  /**
   * A row for one window of a location's week; only {@link Location#replaceWeeklyHours} creates it.
   *
   * @param window the window
   */
  WeeklyHours(OpeningWindow window) {
    this.dayOfWeek = window.day();
    this.opensAt = window.opensAt();
    this.closesAt = window.closesAt();
  }

  /**
   * Whether this row's window opens when another does.
   *
   * @param window the other window
   * @return true for the same day and open time
   */
  boolean opensWith(OpeningWindow window) {
    return dayOfWeek == window.day() && opensAt.equals(window.opensAt());
  }

  /**
   * Moves the closing time.
   *
   * @param closesAt the local time it closes
   */
  void closeAt(LocalTime closesAt) {
    this.closesAt = closesAt;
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

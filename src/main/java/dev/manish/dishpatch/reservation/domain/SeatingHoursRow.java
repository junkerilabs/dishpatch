package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.DayOfWeek;
import java.time.LocalTime;

/**
 * One stored {@link SeatingHours}. Created and removed only through {@link ReservationSettings}.
 */
@Entity
@Table(name = "reservation_hours")
public class SeatingHoursRow extends TenantOwnedEntity {

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private DayOfWeek dayOfWeek;

  @Column(nullable = false, updatable = false)
  private LocalTime firstSeatingAt;

  @Column(nullable = false, updatable = false)
  private LocalTime lastSeatingAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected SeatingHoursRow() {}

  /**
   * A row for one stretch of the week.
   *
   * @param hours the day and times
   */
  SeatingHoursRow(SeatingHours hours) {
    this.dayOfWeek = hours.day();
    this.firstSeatingAt = hours.firstSeatingAt();
    this.lastSeatingAt = hours.lastSeatingAt();
  }

  /**
   * What the row holds.
   *
   * @return the day and times
   */
  SeatingHours hours() {
    return new SeatingHours(dayOfWeek, firstSeatingAt, lastSeatingAt);
  }
}

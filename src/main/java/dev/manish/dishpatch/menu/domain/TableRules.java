package dev.manish.dishpatch.menu.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * How a location's staff serve a table (KAN-485).
 *
 * @param asksGuests whether tills ask how many guests sit down
 * @param seatsOn whether a dish is for one guest's place, so that the bill can be split by it
 * @param coursesOn whether food goes to the kitchen in courses
 * @param longAfter the minutes after which a table's time turns yellow
 * @param tooLongAfter the minutes after which it turns red
 */
@Embeddable
public record TableRules(
    @Column(name = "asks_guests", nullable = false) boolean asksGuests,
    @Column(name = "seats_on", nullable = false) boolean seatsOn,
    @Column(name = "courses_on", nullable = false) boolean coursesOn,
    @Column(name = "long_after_minutes", nullable = false) int longAfter,
    @Column(name = "too_long_after_minutes", nullable = false) int tooLongAfter) {

  /** A day, the longest of the two times. */
  public static final int MINUTES_MAX = 1440;

  /** Everything asked; an hour is long, and an hour and a half too long. */
  public static final TableRules DEFAULT = new TableRules(true, true, true, 60, 90);

  /**
   * Checks the times.
   *
   * @throws IllegalArgumentException if they are not in order or longer than a day
   */
  public TableRules {
    if (longAfter < 1 || tooLongAfter <= longAfter || tooLongAfter > MINUTES_MAX) {
      throw new IllegalArgumentException("A table is here long before it is here too long");
    }
  }
}

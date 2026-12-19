package dev.manish.dishpatch.location.domain;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Objects;

/**
 * One stretch of opening hours on a day of the week, in the location's own time zone.
 *
 * <p>A close time at or before the open time runs past midnight and belongs to the day it started
 * on (BR-020). A close time of 00:00 is the end of the day (BR-021), and 00:00 to 00:00 is the
 * whole day.
 *
 * @param day the day the window starts on
 * @param opensAt the local time it opens
 * @param closesAt the local time it closes
 */
public record OpeningWindow(DayOfWeek day, LocalTime opensAt, LocalTime closesAt) {

  /** Checks the parts are present and that the window has a length. */
  public OpeningWindow {
    Objects.requireNonNull(day, "day");
    Objects.requireNonNull(opensAt, "opensAt");
    Objects.requireNonNull(closesAt, "closesAt");
    if (opensAt.equals(closesAt) && !opensAt.equals(LocalTime.MIDNIGHT)) {
      throw new IllegalArgumentException("an opening window must not open and close at once");
    }
  }
}

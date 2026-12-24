package dev.manish.dishpatch.reservation.domain;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Objects;

/**
 * The times on one day of the week when a location seats booked parties, in its own time zone. A
 * last seating earlier than the first runs past midnight and belongs to the day it started on, as
 * opening hours do (BR-020).
 *
 * @param day the day of the first seating
 * @param firstSeatingAt the earliest time a party may book
 * @param lastSeatingAt the latest time a party may book, itself included
 */
public record SeatingHours(DayOfWeek day, LocalTime firstSeatingAt, LocalTime lastSeatingAt) {

  /** Checks the parts are present. */
  public SeatingHours {
    Objects.requireNonNull(day, "day");
    Objects.requireNonNull(firstSeatingAt, "firstSeatingAt");
    Objects.requireNonNull(lastSeatingAt, "lastSeatingAt");
  }
}

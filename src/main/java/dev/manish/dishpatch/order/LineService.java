package dev.manish.dishpatch.order;

import dev.manish.dishpatch.menu.DiningRooms.Course;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * How a dish is served: to whom at the table, and with which course (KAN-485, KAN-486).
 *
 * @param seat the guest's place at the table, from 1; empty for a dish that the table shares
 * @param course the course, with its name when the dish was ordered; empty for none
 * @param held whether the dish waits for staff to send its course. The kitchen does not make it yet
 * @param sentAt when staff sent it; empty for one that is held or went to the kitchen at once
 * @param servedAt when staff took it out to the table; empty until they said so
 */
public record LineService(
    Optional<Integer> seat,
    Optional<Course> course,
    boolean held,
    Optional<Instant> sentAt,
    Optional<Instant> servedAt) {

  /** For the whole table, made at once. */
  public static final LineService NONE =
      new LineService(
          Optional.empty(), Optional.empty(), false, Optional.empty(), Optional.empty());

  /** The highest seat. */
  public static final int SEAT_MAX = 99;

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if a dish is held without a course or after it was sent, or
   *     the seat is out of range
   */
  public LineService {
    Objects.requireNonNull(seat, "seat");
    Objects.requireNonNull(course, "course");
    Objects.requireNonNull(sentAt, "sentAt");
    Objects.requireNonNull(servedAt, "servedAt");
    if (seat.filter(number -> number < 1 || number > SEAT_MAX).isPresent()) {
      throw new IllegalArgumentException("A seat is 1 to %d".formatted(SEAT_MAX));
    }
    if (held && (course.isEmpty() || sentAt.isPresent() || servedAt.isPresent())) {
      throw new IllegalArgumentException("A held dish waits for its course");
    }
  }
}

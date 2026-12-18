package dev.manish.dishpatch.shared.validation;

import org.jspecify.annotations.Nullable;

/**
 * The two ends of a range that {@link TimeRange} checks. A request DTO implements it by returning
 * its own start and end fields.
 *
 * @param <T> the type of the ends, such as {@link java.time.Instant} or {@link java.time.LocalTime}
 */
public interface RangeBounds<T extends Comparable<? super T>> {

  /**
   * Where the range starts.
   *
   * @return the start, or {@code null} if not given
   */
  @Nullable T rangeStart();

  /**
   * Where the range ends.
   *
   * @return the end, or {@code null} if not given
   */
  @Nullable T rangeEnd();
}

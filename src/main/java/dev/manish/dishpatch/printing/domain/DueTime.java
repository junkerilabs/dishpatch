package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.time.Instant;

/** When the order should be ready, as far as the order knows it. */
public sealed interface DueTime {

  /** No due time is known. */
  DueTime UNKNOWN = new Unknown();

  /** A known time. */
  static DueTime at(Instant time) {
    return new At(time);
  }

  /** Only an estimate in minutes from now. */
  static DueTime inMinutes(int minutes) {
    return new InMinutes(minutes);
  }

  /**
   * A known time.
   *
   * @param time when the order is due
   */
  record At(Instant time) implements DueTime {
    /** Requires the time. */
    public At {
      requireNonNull(time, "time");
    }
  }

  /**
   * An estimate in minutes, printed when no time is known.
   *
   * @param minutes estimated preparation minutes
   */
  record InMinutes(int minutes) implements DueTime {
    /** Requires a positive estimate. */
    public InMinutes {
      if (minutes <= 0) {
        throw new IllegalArgumentException("minutes must be positive, got %d".formatted(minutes));
      }
    }
  }

  /** No due time is known. */
  record Unknown() implements DueTime {}
}

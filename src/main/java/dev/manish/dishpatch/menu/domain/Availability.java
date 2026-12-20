package dev.manish.dishpatch.menu.domain;

import java.time.Instant;

/** Whether customers can order an item. */
public enum Availability {
  /** Shown and orderable. */
  AVAILABLE,

  /** Shown but not orderable, until a time or until staff change it. */
  SOLD_OUT,

  /** Not shown to customers. */
  HIDDEN;

  /**
   * The availability customers see at a moment: sold out until a time that has passed counts as
   * available.
   *
   * @param soldOutUntil when a sold-out item comes back, or {@code null} for no set time
   * @param now the moment
   * @return the availability
   */
  public Availability at(Instant soldOutUntil, Instant now) {
    if (this == SOLD_OUT && soldOutUntil != null && !now.isBefore(soldOutUntil)) {
      return AVAILABLE;
    }
    return this;
  }
}

package dev.manish.dishpatch.timeclock.domain;

/** What a person does at the time clock. */
public enum PunchKind {
  /** Begins a shift. */
  CLOCK_IN,
  /** Ends a shift, and a break that is still on. */
  CLOCK_OUT,
  /** Begins a break that counts as work. */
  START_PAID_BREAK,
  /** Begins a break that doesn't count as work. */
  START_UNPAID_BREAK,
  /** Ends the break. */
  END_BREAK;

  /**
   * Whether it begins a break, paid or not.
   *
   * @return true for either kind
   */
  public boolean startsBreak() {
    return this == START_PAID_BREAK || this == START_UNPAID_BREAK;
  }
}

package dev.manish.dishpatch.timeclock.api;

/** What each row of a time sheet's file is. */
public enum TimeSheetRows {
  /** One row for each person, with all their hours of the days. */
  PEOPLE,
  /** One row for each person and week, as payroll wants them. */
  WEEKS,
  /** One row for each shift, with its times. */
  SHIFTS
}

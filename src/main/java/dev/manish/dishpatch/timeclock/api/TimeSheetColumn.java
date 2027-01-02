package dev.manish.dishpatch.timeclock.api;

/** What somebody can choose for the file of a time sheet (KAN-512), in the order of its columns. */
public enum TimeSheetColumn {
  /** The person's name. */
  EMPLOYEE,
  /** The number that payroll knows them by. */
  EMPLOYEE_NUMBER,
  /** The name of the location. */
  LOCATION,
  /** When they clocked in, for a row of one shift. */
  CLOCKED_IN,
  /** When they clocked out, for a row of one shift. */
  CLOCKED_OUT,
  /** The hours that are not overtime. */
  REGULAR_HOURS,
  /** The hours over the location's limit of a week. */
  OVERTIME_HOURS,
  /** All hours that count as work. */
  TOTAL_HOURS,
  /** Whether a manager added or changed the shift, or how many of them. */
  CORRECTED,
  /** Which shift misses a time or doesn't fit. */
  NEEDS_A_LOOK,
  /** The time on paid breaks. */
  PAID_BREAKS,
  /** The time on unpaid breaks. */
  UNPAID_BREAKS,
  /** The cash tips said when clocking out. */
  CASH_TIPS,
  /** What the hours cost, only for whoever sees what people earn (KAN-513). */
  PAY
}

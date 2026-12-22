package dev.manish.dishpatch.loyalty.domain;

/**
 * How many points one manual adjustment may add or remove, by the role of the member of staff who
 * makes it (KAN-127). Owners may make any adjustment the ledger takes; managers make small ones,
 * such as a goodwill gesture after a complaint, and leave larger ones to an owner. A manager may
 * also add at most {@value #MANAGER_DAILY_POINTS} points in 24 hours across all members, so
 * splitting a large adjustment into small ones gains nothing (KAN-261). Pure.
 */
public enum AdjustmentLimit {

  /** Owners: up to a million points either way, the most legacy allowed. */
  OWNER(1_000_000),

  /** Managers: up to {@value #MANAGER_POINTS} points either way per adjustment. */
  MANAGER(AdjustmentLimit.MANAGER_POINTS);

  /** The most points a manager may add or remove in one adjustment. */
  public static final int MANAGER_POINTS = 500;

  /** The most points a manager may add across all members in 24 hours. */
  public static final int MANAGER_DAILY_POINTS = 1_000;

  /**
   * How many adjustments one member of staff makes in 24 hours before owners are alerted, and again
   * at each further multiple.
   */
  public static final int ALERT_EVERY = 10;

  private final int points;

  /** Binds each role to its limit. */
  AdjustmentLimit(int points) {
    this.points = points;
  }

  /**
   * Whether owners are alerted after a member of staff's adjustment: at each {@value
   * #ALERT_EVERY}th in 24 hours, and never when they have made none.
   *
   * @param dailyAdjustments how many adjustments the member of staff made in the last 24 hours
   * @return true at 10, 20, 30 and so on
   */
  public static boolean alertsAt(long dailyAdjustments) {
    return dailyAdjustments > 0 && dailyAdjustments % ALERT_EVERY == 0;
  }

  /**
   * The most points one adjustment may add or remove.
   *
   * @return the limit, the same either way
   */
  public int points() {
    return points;
  }

  /**
   * Whether an adjustment of the given points is within the limit.
   *
   * @param adjustment the signed points
   * @return true for non-zero points no larger than the limit either way
   */
  public boolean allows(int adjustment) {
    return adjustment != 0 && Math.abs((long) adjustment) <= points;
  }
}

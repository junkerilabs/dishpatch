package dev.manish.dishpatch.loyalty.domain;

/**
 * How many points one manual adjustment may add or remove, by the role of the member of staff who
 * makes it (KAN-127). Owners may make any adjustment the ledger takes; managers make small ones,
 * such as a goodwill gesture after a complaint, and leave larger ones to an owner. Pure.
 */
public enum AdjustmentLimit {

  /** Owners: up to a million points either way, the most legacy allowed. */
  OWNER(1_000_000),

  /** Managers: up to {@value #MANAGER_POINTS} points either way per adjustment. */
  MANAGER(AdjustmentLimit.MANAGER_POINTS);

  /** The most points a manager may add or remove in one adjustment. */
  public static final int MANAGER_POINTS = 500;

  private final int points;

  /** Binds each role to its limit. */
  AdjustmentLimit(int points) {
    this.points = points;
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

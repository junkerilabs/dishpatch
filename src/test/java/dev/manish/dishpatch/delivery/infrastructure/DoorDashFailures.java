package dev.manish.dishpatch.delivery.infrastructure;

import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;

/** Makes DoorDash's failures for tests outside this package. */
public final class DoorDashFailures {

  private DoorDashFailures() {}

  /**
   * DoorDash did not answer.
   *
   * @return the failure
   */
  public static DoorDashException.Unavailable unavailable() {
    return new DoorDashException.Unavailable("DoorDash could not be reached");
  }

  /**
   * DoorDash said no.
   *
   * @param refusal what kind of refusal
   * @param detail its explanation
   * @return the failure
   */
  public static DoorDashException.Refused refused(Refusal refusal, String detail) {
    return new DoorDashException.Refused(refusal, detail);
  }
}

package dev.manish.dishpatch.shared.security;

/** What a paired device is for (KAN-362), which decides what its token opens. */
public enum DeviceKind {

  /** A till, where staff take orders. */
  TILL,

  /** A screen in the kitchen, which shows what to cook. */
  KITCHEN;

  /**
   * The role the device's token carries.
   *
   * @return the role, such as {@code DEVICE_TILL}
   */
  public String role() {
    return "DEVICE_" + name();
  }
}

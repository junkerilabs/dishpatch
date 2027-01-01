package dev.manish.dishpatch.shared.security;

/** What a paired device is for (KAN-362), which decides what its token opens. */
public enum DeviceKind {

  /** A till, where staff take orders. */
  TILL,

  /** A screen in the kitchen, which shows what to cook. */
  KITCHEN,

  /** A program on the computer of a till that is not ours, which passes on its orders (KAN-433). */
  TILL_LINK,

  /** A program that reads the emails other websites send about orders (KAN-433). */
  ORDER_READER;

  /**
   * The role the device's token carries.
   *
   * @return the role, such as {@code DEVICE_TILL}
   */
  public String role() {
    return "DEVICE_" + name();
  }

  /**
   * Whether it is a program that nobody works at. A location has one of each kind at most, and none
   * of them counts toward how many tills and kitchen screens it may have.
   *
   * @return false for a till and a kitchen screen
   */
  public boolean isProgram() {
    return this == TILL_LINK || this == ORDER_READER;
  }
}

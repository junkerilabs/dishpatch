package dev.manish.dishpatch.menu.domain;

/** Which menu an item or a category is on (KAN-302). */
public enum OfferedFor {
  /** Everyday orders only. */
  EVERYDAY,
  /** Catering orders only; it never shows on the everyday menu. */
  CATERING,
  /** Both menus. */
  BOTH;

  /**
   * Whether it is on the everyday menu.
   *
   * @return false for catering only
   */
  public boolean everyday() {
    return this != CATERING;
  }

  /**
   * Whether it is on the catering menu.
   *
   * @return false for everyday only
   */
  public boolean catering() {
    return this != EVERYDAY;
  }
}

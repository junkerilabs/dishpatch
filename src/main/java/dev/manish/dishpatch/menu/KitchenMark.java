package dev.manish.dishpatch.menu;

import java.util.Optional;

/**
 * How a category or a dish stands out on the kitchen's tickets. A dish follows its category in each
 * part that it does not choose itself.
 *
 * @param icon the icon at its right, or empty for none
 * @param color the color of the dish and of the comments under it, or empty for none
 */
public record KitchenMark(Optional<KitchenIcon> icon, Optional<KitchenColor> color) {

  /** Nothing that stands out. */
  public static final KitchenMark NONE = new KitchenMark(Optional.empty(), Optional.empty());

  /**
   * A mark from parts that may be missing.
   *
   * @param icon the icon, or {@code null} for none
   * @param color the color, or {@code null} for none
   * @return the mark
   */
  public static KitchenMark of(KitchenIcon icon, KitchenColor color) {
    return new KitchenMark(Optional.ofNullable(icon), Optional.ofNullable(color));
  }
}

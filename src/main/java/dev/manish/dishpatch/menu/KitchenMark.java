package dev.manish.dishpatch.menu;

import java.util.Optional;

/**
 * How a category or a dish stands out on the kitchen's tickets. A dish follows its category in each
 * part that it does not choose itself.
 *
 * @param icon the icon at its right, or empty for none
 * @param color the color of the dish and of the comments under it, or empty for none
 * @param slow whether it takes longer than most, so that a cook starts it first; empty for a dish
 *     that follows its category
 */
public record KitchenMark(
    Optional<KitchenIcon> icon, Optional<KitchenColor> color, Optional<Boolean> slow) {

  /** Nothing that stands out. */
  public static final KitchenMark NONE = of(null, null, null);

  /**
   * A mark from parts that may be missing.
   *
   * @param icon the icon, or {@code null} for none
   * @param color the color, or {@code null} for none
   * @param slow whether it takes longer than most, or {@code null} when nothing says so
   * @return the mark
   */
  public static KitchenMark of(KitchenIcon icon, KitchenColor color, Boolean slow) {
    return new KitchenMark(
        Optional.ofNullable(icon), Optional.ofNullable(color), Optional.ofNullable(slow));
  }

  /**
   * Whether the dish takes longer than most.
   *
   * @return true when it does
   */
  public boolean isSlow() {
    return slow.orElse(false);
  }
}

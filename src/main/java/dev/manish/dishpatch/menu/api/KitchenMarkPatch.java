package dev.manish.dishpatch.menu.api;

import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenIcon;
import dev.manish.dishpatch.menu.KitchenMark;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Optional;

/**
 * How a category or a dish stands out in the kitchen, in a JSON Merge Patch: a part left out stays,
 * and one set to {@code null} goes away.
 */
abstract class KitchenMarkPatch {

  @Schema(
      types = {"string", "null"},
      description = "The icon on the kitchen's tickets; null removes it")
  private KitchenIcon kitchenIcon;

  @Schema(
      types = {"string", "null"},
      description = "The color on the kitchen's tickets; null removes it")
  private KitchenColor kitchenColor;

  @Schema(
      types = {"boolean", "null"},
      description =
          "Whether it takes longer than most, so that a cook starts it first. For an item, null"
              + " follows its category")
  private Boolean kitchenSlow;

  private boolean kitchenIconSent;
  private boolean kitchenColorSent;
  private boolean kitchenSlowSent;

  /**
   * The new icon as sent.
   *
   * @return the icon, or {@code null} when left out or removed
   */
  public KitchenIcon getKitchenIcon() {
    return kitchenIcon;
  }

  /**
   * Sets the new icon; {@code null} removes it.
   *
   * @param kitchenIcon the icon
   */
  public void setKitchenIcon(KitchenIcon kitchenIcon) {
    this.kitchenIcon = kitchenIcon;
    this.kitchenIconSent = true;
  }

  /**
   * The new color as sent.
   *
   * @return the color, or {@code null} when left out or removed
   */
  public KitchenColor getKitchenColor() {
    return kitchenColor;
  }

  /**
   * Sets the new color; {@code null} removes it.
   *
   * @param kitchenColor the color
   */
  public void setKitchenColor(KitchenColor kitchenColor) {
    this.kitchenColor = kitchenColor;
    this.kitchenColorSent = true;
  }

  /**
   * Whether it takes longer, as sent.
   *
   * @return the answer, or {@code null} when left out or removed
   */
  public Boolean getKitchenSlow() {
    return kitchenSlow;
  }

  /**
   * Says whether it takes longer; {@code null} removes the answer.
   *
   * @param kitchenSlow whether it does
   */
  public void setKitchenSlow(Boolean kitchenSlow) {
    this.kitchenSlow = kitchenSlow;
    this.kitchenSlowSent = true;
  }

  /**
   * What the patch makes of a mark.
   *
   * @param now the mark before it
   * @return the mark after it
   */
  KitchenMark applyTo(KitchenMark now) {
    return new KitchenMark(
        kitchenIconSent ? Optional.ofNullable(kitchenIcon) : now.icon(),
        kitchenColorSent ? Optional.ofNullable(kitchenColor) : now.color(),
        kitchenSlowSent ? Optional.ofNullable(kitchenSlow) : now.slow());
  }
}

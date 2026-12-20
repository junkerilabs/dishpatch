package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

/**
 * How one receipt line prints.
 *
 * @param alignment justification
 * @param bold bold text
 * @param tall double height; keeps the full line width
 * @param wide double width; half as many columns fit
 * @param inverted white on black
 */
public record LineStyle(
    Alignment alignment, boolean bold, boolean tall, boolean wide, boolean inverted) {

  /** Left-aligned, normal-size text. */
  public static final LineStyle NORMAL = new LineStyle(Alignment.LEFT, false, false, false, false);

  /** Requires an alignment. */
  public LineStyle {
    requireNonNull(alignment, "alignment");
  }

  /** This style with another alignment. */
  public LineStyle aligned(Alignment newAlignment) {
    return new LineStyle(newAlignment, bold, tall, wide, inverted);
  }

  /** This style in bold. */
  public LineStyle withBold() {
    return new LineStyle(alignment, true, tall, wide, inverted);
  }

  /** This style at double height. */
  public LineStyle withTall() {
    return new LineStyle(alignment, bold, true, wide, inverted);
  }

  /** This style at double width. */
  public LineStyle withWide() {
    return new LineStyle(alignment, bold, tall, true, inverted);
  }

  /** This style white on black. */
  public LineStyle withInverted() {
    return new LineStyle(alignment, bold, tall, wide, true);
  }
}

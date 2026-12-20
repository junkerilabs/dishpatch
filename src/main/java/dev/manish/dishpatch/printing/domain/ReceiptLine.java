package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

/**
 * One printed line: text that is already printable and fits its width, and its style. A preview can
 * draw the same lines, so what staff see is exactly what prints.
 *
 * @param text printable text, one character per column
 * @param style how the line prints
 */
public record ReceiptLine(String text, LineStyle style) {

  /** Requires both parts. */
  public ReceiptLine {
    requireNonNull(text, "text");
    requireNonNull(style, "style");
  }
}

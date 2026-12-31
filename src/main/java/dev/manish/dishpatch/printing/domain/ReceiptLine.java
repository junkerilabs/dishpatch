package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

/**
 * One printed line: text that is already printable and fits its width, and its style. A preview can
 * draw the same lines, so what staff see is exactly what prints.
 *
 * @param text printable text, one character per column
 * @param style how the text prints
 * @param value printable text after it on the same line, bold and double width, or empty
 */
public record ReceiptLine(String text, LineStyle style, String value) {

  /** Requires every part. */
  public ReceiptLine {
    requireNonNull(text, "text");
    requireNonNull(style, "style");
    requireNonNull(value, "value");
  }

  /** A line in one style. */
  public ReceiptLine(String text, LineStyle style) {
    this(text, style, "");
  }
}

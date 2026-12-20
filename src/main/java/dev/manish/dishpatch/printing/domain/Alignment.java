package dev.manish.dishpatch.printing.domain;

/** Horizontal justification of a printed line (ESC a). */
public enum Alignment {
  /** Flush left, the printer's default. */
  LEFT,
  /** Centred in the print area. */
  CENTER,
  /** Flush right. */
  RIGHT
}

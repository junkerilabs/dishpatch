package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

/**
 * The physical details of one printer model that layout and commands depend on. Add a profile only
 * for a model checked on a real device; layouts read the line width from here, never from a
 * constant.
 *
 * @param name what the profile describes, for logs and settings
 * @param headDots printable dots across the head
 * @param dotsPerColumn dots one Font A character takes
 * @param marginDots blank dots kept on each side (GS L and GS W)
 * @param defaultCodeTable ESC t table number for Windows-1252 when a location sets none
 * @param cutFeedDots dots fed before the cut (GS V 66 n)
 */
public record PrinterProfile(
    String name,
    int headDots,
    int dotsPerColumn,
    int marginDots,
    int defaultCodeTable,
    int cutFeedDots) {

  /**
   * The HSPOS HS-C830ULWB 80 mm cloud printer: a 576-dot head, 12-dot Font A columns and a 24-dot
   * margin on each side, leaving 44 columns. These are the settings the legacy backend printed
   * with; a real HS-C830ULWB printed its test page with them on Dec 21, 2026 (KAN-142, which also
   * records what was and wasn't confirmed about the device).
   */
  public static final PrinterProfile HSPOS_HS_C830ULWB =
      new PrinterProfile("HSPOS HS-C830ULWB 80 mm", 576, 12, 24, 16, 0);

  /** Validates the values against what the ESC/POS commands can carry. */
  public PrinterProfile {
    requireNonNull(name, "name");
    if (headDots <= 0 || dotsPerColumn <= 0 || marginDots < 0 || headDots <= 2 * marginDots) {
      throw new IllegalArgumentException("print area must be wider than the margins");
    }
    if ((headDots - 2 * marginDots) / dotsPerColumn < 2) {
      throw new IllegalArgumentException("print area must hold at least two columns");
    }
    EscPosBuilder.checkByte(defaultCodeTable, "defaultCodeTable");
    EscPosBuilder.checkByte(cutFeedDots, "cutFeedDots");
  }

  /** Dots between the margins. */
  public int printAreaDots() {
    return headDots - 2 * marginDots;
  }

  /** Font A characters that fit on one normal-width line. */
  public int columns() {
    return printAreaDots() / dotsPerColumn;
  }
}

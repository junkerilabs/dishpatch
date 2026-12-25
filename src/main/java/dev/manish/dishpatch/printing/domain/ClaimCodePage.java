package dev.manish.dishpatch.printing.domain;

import java.util.List;

/**
 * The page a printer prints when it is added, with the code that proves the person adding it can
 * see it (KAN-269). It names no restaurant: if someone types in another restaurant's CPU id, that
 * restaurant learns nothing about them, and they learn nothing from it.
 */
public final class ClaimCodePage {

  private static final LineStyle TITLE =
      LineStyle.NORMAL.withBold().withTall().aligned(Alignment.CENTER);

  private static final LineStyle CENTERED = LineStyle.NORMAL.aligned(Alignment.CENTER);

  /** Static access only. */
  private ClaimCodePage() {}

  /**
   * The page's lines.
   *
   * @param platform the platform's name
   * @param code the claim code
   * @param minutes how long the code works
   * @param writer lays the lines out for the printer
   * @return the lines
   */
  public static List<ReceiptLine> lines(
      String platform, String code, long minutes, ReceiptWriter writer) {
    return writer
        .line("PRINTER CODE", TITLE)
        .rule('=')
        .line(code, TITLE)
        .rule('=')
        .wrap(
            "To finish adding this printer in %s, enter this code within %d minutes."
                .formatted(platform, minutes),
            CENTERED)
        .wrap("If nobody here is adding this printer, throw this page away.", CENTERED)
        .lines();
  }
}

package dev.manish.dishpatch.printing.domain;

import java.util.List;

/** Turns receipt lines into ESC/POS bytes, emitting a style command only when the style changes. */
public final class EscPosRenderer {

  private static final int TOP_FEED_LINES = 1;
  private static final int BOTTOM_FEED_LINES = 3;

  /** Static access only. */
  private EscPosRenderer() {}

  /**
   * The printer bytes for a document.
   *
   * @param lines the laid-out lines, from a {@link ReceiptWriter} with the same charset and profile
   * @param profile the printer the document is for
   * @param charset how text is encoded
   * @param codeTable the ESC t table for Windows-1252
   */
  public static byte[] render(
      List<ReceiptLine> lines, PrinterProfile profile, ReceiptCharset charset, int codeTable) {
    EscPosBuilder builder =
        new EscPosBuilder(charset, codeTable)
            .initialize()
            .printArea(profile.marginDots(), profile.printAreaDots())
            .feed(TOP_FEED_LINES);
    LineStyle current = LineStyle.NORMAL;
    for (ReceiptLine line : lines) {
      LineStyle next = line.style();
      if (next.alignment() != current.alignment()) {
        builder.align(next.alignment());
      }
      if (next.bold() != current.bold()) {
        builder.bold(next.bold());
      }
      if (next.wide() != current.wide() || next.tall() != current.tall()) {
        builder.size(next.wide() ? 2 : 1, next.tall() ? 2 : 1);
      }
      if (next.inverted() != current.inverted()) {
        builder.inverted(next.inverted());
      }
      builder.line(line.text());
      current = next;
    }
    if (current.inverted()) {
      builder.inverted(false);
    }
    if (current.bold()) {
      builder.bold(false);
    }
    if (current.wide() || current.tall()) {
      builder.size(1, 1);
    }
    if (current.alignment() != Alignment.LEFT) {
      builder.align(Alignment.LEFT);
    }
    return builder.feed(BOTTOM_FEED_LINES).cut(profile.cutFeedDots()).build();
  }
}

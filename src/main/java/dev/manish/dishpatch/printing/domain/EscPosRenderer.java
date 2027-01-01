package dev.manish.dishpatch.printing.domain;

import java.util.ArrayList;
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
   * @return the bytes, in one piece
   */
  public static byte[] render(
      List<ReceiptLine> lines, PrinterProfile profile, ReceiptCharset charset, int codeTable) {
    return renderPart(lines, profile, charset, codeTable, true, true);
  }

  /**
   * The printer bytes for a document, split at line boundaries into parts that each fit in {@code
   * maxBytes}, so a long order still prints (KAN-271). Each part starts from the printer's reset
   * state; only the first feeds at the top and only the last feeds and cuts, so the parts print as
   * one ticket.
   *
   * @param lines the laid-out lines, from a {@link ReceiptWriter} with the same charset and profile
   * @param profile the printer the document is for
   * @param charset how text is encoded
   * @param codeTable the ESC t table for Windows-1252
   * @param maxBytes the most one part may hold
   * @return the parts, in printing order; one part when the document fits
   * @throws IllegalArgumentException when a single line can't fit in a part
   */
  public static List<byte[]> renderInParts(
      List<ReceiptLine> lines,
      PrinterProfile profile,
      ReceiptCharset charset,
      int codeTable,
      int maxBytes) {
    byte[] whole = render(lines, profile, charset, codeTable);
    if (whole.length <= maxBytes) {
      return List.of(whole);
    }
    List<byte[]> parts = new ArrayList<>();
    int from = 0;
    while (from < lines.size()) {
      boolean first = from == 0;
      int to = from + 1;
      // Each part is checked as it will be sent: the last one with its bottom feed and cut.
      byte[] part =
          renderPart(
              lines.subList(from, to), profile, charset, codeTable, first, to == lines.size());
      if (part.length > maxBytes) {
        throw new IllegalArgumentException("A single line is longer than a print job may be");
      }
      // Adds lines while the part, closed as the last one would be, still fits.
      while (to < lines.size()) {
        byte[] longer =
            renderPart(
                lines.subList(from, to + 1),
                profile,
                charset,
                codeTable,
                first,
                to + 1 == lines.size());
        if (longer.length > maxBytes) {
          break;
        }
        part = longer;
        to++;
      }
      parts.add(part);
      from = to;
    }
    return List.copyOf(parts);
  }

  private static byte[] renderPart(
      List<ReceiptLine> lines,
      PrinterProfile profile,
      ReceiptCharset charset,
      int codeTable,
      boolean first,
      boolean last) {
    EscPosBuilder builder =
        new EscPosBuilder(charset, codeTable)
            .initialize()
            .printArea(profile.marginDots(), profile.printAreaDots());
    if (first) {
      builder.feed(TOP_FEED_LINES);
    }
    LineStyle current = LineStyle.NORMAL;
    int height = 0;
    for (ReceiptLine line : lines) {
      if (profile.lineGapDots() > 0 && height != profile.lineDots(line.style())) {
        height = profile.lineDots(line.style());
        builder.lineHeight(height);
      }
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
      builder.text(line.text());
      current = next;
      if (!line.value().isEmpty()) {
        current = next.withBold().withWide();
        if (!next.bold()) {
          builder.bold(true);
        }
        if (!next.wide()) {
          builder.size(2, next.tall() ? 2 : 1);
        }
        builder.text(line.value());
      }
      builder.line();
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
    if (height > 0) {
      builder.defaultLineHeight();
    }
    return last
        ? builder.feed(BOTTOM_FEED_LINES).cut(profile.cutFeedDots()).build()
        : builder.build();
  }
}

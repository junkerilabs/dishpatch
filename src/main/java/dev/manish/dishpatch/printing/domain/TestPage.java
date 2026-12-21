package dev.manish.dishpatch.printing.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/** A short page that shows a printer is set up and reachable (KAN-141). */
public final class TestPage {

  private static final LineStyle TITLE =
      LineStyle.NORMAL.withBold().withTall().aligned(Alignment.CENTER);

  /** Static access only. */
  private TestPage() {}

  /**
   * The page's lines.
   *
   * @param locationName the location the printer belongs to
   * @param printerName the printer's name
   * @param at when the page was asked for
   * @param zone the location's time zone
   * @param writer lays the lines out for the printer
   * @return the lines
   */
  public static List<ReceiptLine> lines(
      String locationName, String printerName, Instant at, ZoneId zone, ReceiptWriter writer) {
    return writer
        .line("TEST PAGE", TITLE)
        .rule('=')
        .wrap(locationName, LineStyle.NORMAL)
        .wrap("Printer: %s".formatted(printerName), LineStyle.NORMAL)
        .line(
            "Printed %s, %s"
                .formatted(ReceiptFormats.date(at, zone), ReceiptFormats.time(at, zone)))
        .rule('=')
        .wrap(
            "If you can read this, the printer is ready.",
            LineStyle.NORMAL.aligned(Alignment.CENTER))
        .lines();
  }
}

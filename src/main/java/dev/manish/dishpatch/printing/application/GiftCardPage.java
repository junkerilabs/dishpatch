package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.payment.GiftCardSlip;
import dev.manish.dishpatch.printing.domain.Alignment;
import dev.manish.dishpatch.printing.domain.LineStyle;
import dev.manish.dishpatch.printing.domain.ReceiptFormats;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import java.util.List;
import java.util.Locale;

/** The slip of a gift card, which the guest takes home and pays with (KAN-500). */
final class GiftCardPage {

  private static final LineStyle CENTER = LineStyle.NORMAL.aligned(Alignment.CENTER);

  private static final LineStyle LARGE = CENTER.withBold().withTall();

  /** Holds only the layout. */
  private GiftCardPage() {}

  /**
   * Lays the slip out.
   *
   * @param slip the card
   * @param locationName the restaurant's name
   * @param locale how amounts are written
   * @param writer writes for the printer's paper
   * @return the lines
   */
  static List<ReceiptLine> lines(
      GiftCardSlip slip, String locationName, Locale locale, ReceiptWriter writer) {
    writer
        .line("GIFT CARD", LARGE)
        .wrap(locationName, CENTER)
        .rule('=')
        .line(
            ReceiptFormats.money(slip.balance().amount(), slip.balance().currency(), locale),
            LARGE);
    slip.recipient().ifPresent(name -> writer.wrap("For %s".formatted(name), CENTER));
    writer
        .rule('-')
        .line(slip.code(), LARGE)
        .rule('-')
        .wrap(
            "Show this code when you pay. Keep it safe, because whoever has it can spend the card."
                + " It never expires, and there are no fees.",
            CENTER);
    return writer.lines();
  }
}

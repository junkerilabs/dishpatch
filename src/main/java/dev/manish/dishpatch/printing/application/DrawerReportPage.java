package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.payment.DrawerReport.Movement;
import dev.manish.dishpatch.payment.DrawerReport.OtherWay;
import dev.manish.dishpatch.printing.domain.Alignment;
import dev.manish.dishpatch.printing.domain.LineStyle;
import dev.manish.dishpatch.printing.domain.ReceiptFormats;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** What a till's drawer session came to, on paper (KAN-377). */
final class DrawerReportPage {

  private static final LineStyle TITLE =
      LineStyle.NORMAL.withBold().withTall().aligned(Alignment.CENTER);

  private static final LineStyle BOLD = LineStyle.NORMAL.withBold();

  private final ReceiptWriter writer;
  private final ZoneId zone;
  private final Locale locale;

  private DrawerReportPage(ReceiptWriter writer, ZoneId zone, Locale locale) {
    this.writer = writer;
    this.zone = zone;
    this.locale = locale;
  }

  /**
   * The page's lines.
   *
   * @param report the session
   * @param locationName the till's location
   * @param zone the location's time zone
   * @param locale how the location writes money
   * @param writer lays the lines out for the printer
   * @return the lines
   */
  static List<ReceiptLine> lines(
      DrawerReport report, String locationName, ZoneId zone, Locale locale, ReceiptWriter writer) {
    new DrawerReportPage(writer, zone, locale).write(report, locationName);
    return writer.lines();
  }

  private void write(DrawerReport report, String locationName) {
    writer
        .line("CASH DRAWER", TITLE)
        .wrap(locationName, LineStyle.NORMAL.aligned(Alignment.CENTER))
        .rule('=')
        .row("Opened", when(report.openedAt()), LineStyle.NORMAL)
        .row(
            "Closed",
            report.closing().map(closed -> when(closed.at())).orElse("still open"),
            LineStyle.NORMAL)
        .rule('-');
    amount("Opening cash", report.openingFloat(), "");
    amount(counted("Cash sales", report.cashSaleCount()), report.cashSales(), "");
    amount(counted("Cash refunds", report.cashRefundCount()), report.cashRefunds(), "-");
    DrawerReport.GiftCardWay cards = report.giftCards().cash();
    if (cards.sales() > 0) {
      amount(counted("Gift cards sold", cards.sales()), cards.sold(), "");
    }
    if (cards.payouts() > 0) {
      amount(counted("Gift cards paid out", cards.payouts()), cards.paidOut(), "-");
    }
    amount("Paid in", report.paidIn(), "");
    amount("Paid out", report.paidOut(), "-");
    writer.row("Expected", money(report.expected()), BOLD);
    report
        .closing()
        .ifPresent(closed ->
            writer
                .row("Counted", money(closed.counted()), BOLD)
                .row("Difference", money(closed.difference()), BOLD.withTall()));
    if (!report.otherWays().isEmpty()) {
      writer.rule('-');
      report.otherWays().forEach(this::otherWay);
    }
    DrawerReport.GiftCardWay byCard = report.giftCards().card();
    if (byCard.sales() > 0 || byCard.payouts() > 0) {
      writer.rule('-');
      amount(counted("Gift cards sold by card", byCard.sales()), byCard.sold(), "");
      if (byCard.payouts() > 0) {
        amount(counted("  Given back", byCard.payouts()), byCard.paidOut(), "-");
      }
    }
    if (!report.earlierCounts().isEmpty()) {
      report.closing().ifPresent(closed -> person("Counted by", closed.by(), report));
    }
    writer.rule('-');
    amount(counted("Discounts", report.discountedOrders()), report.discounts(), "");
    amount(counted("Cancelled orders", report.cancelledOrders()), report.cancelledAmount(), "");
    writer.row("Opened without a sale", "%d".formatted(report.noSaleCount()), LineStyle.NORMAL);
    if (!report.movements().isEmpty()) {
      writer.rule('-');
      report.movements().forEach(this::movement);
    }
    report.earlierCounts().forEach(before -> earlier(before, report));
    // The start of the session's id, to find the same session in the admin.
    writer.rule('=').line("Session %.8s".formatted(report.id()));
  }

  /** What was paid by card, or to somebody else, and is in no drawer. */
  private void otherWay(OtherWay way) {
    String name =
        switch (way.type()) {
          case CASH -> "Cash";
          case CARD -> "Card";
          case GRUBHUB -> "Grubhub";
          case DOORDASH -> "DoorDash";
          case UBER_EATS -> "Uber Eats";
          case CUSTOM_TENDER -> "Your own ways to pay";
          case GIFT_CARD -> "Gift cards";
          case CARD_READER -> "Card reader";
        };
    amount(counted(name, way.saleCount()), way.sales(), "");
    if (way.tips().minorUnits() > 0) {
      amount("  Tips in it", way.tips(), "");
    }
    if (way.refundCount() > 0) {
      amount(counted("  Given back", way.refundCount()), way.refunds(), "-");
    }
  }

  /** A count that no longer stands stays on the report, with who made it and who undid it. */
  private void earlier(DrawerReport.EarlierCount before, DrawerReport report) {
    writer
        .rule('-')
        .row("Counted before", money(before.closing().counted()), LineStyle.NORMAL)
        .row("Difference then", money(before.closing().difference()), LineStyle.NORMAL);
    person("Counted by", before.closing().by(), report);
    writer.row("Opened again", when(before.reopenedAt()), LineStyle.NORMAL);
    person("Opened by", before.reopenedBy(), report);
    before.approvedBy().ifPresent(manager -> person("Approved by", manager, report));
    writer.wrap("  %s".formatted(before.reason()), LineStyle.NORMAL);
  }

  private void person(String label, UUID person, DrawerReport report) {
    report.nameOf(person).ifPresent(name -> writer.row(label, name, LineStyle.NORMAL));
  }

  private void movement(Movement movement) {
    String time = ReceiptFormats.time(movement.at(), zone);
    if (movement.kind() == DrawerMovementKind.NO_SALE) {
      writer.line("%s No sale".formatted(time));
    } else if (movement.kind() == DrawerMovementKind.PAY_IN) {
      amount("%s Paid in".formatted(time), movement.amount(), "");
    } else {
      amount("%s Paid out".formatted(time), movement.amount(), "-");
    }
    writer.wrap("  %s".formatted(movement.reason()), LineStyle.NORMAL);
  }

  private void amount(String label, Money amount, String sign) {
    writer.row(
        label,
        "%s%s".formatted(amount.minorUnits() == 0 ? "" : sign, money(amount)),
        LineStyle.NORMAL);
  }

  private String money(Money amount) {
    return ReceiptFormats.money(amount.amount(), amount.currency(), locale);
  }

  private String when(Instant at) {
    return "%s, %s".formatted(ReceiptFormats.date(at, zone), ReceiptFormats.time(at, zone));
  }

  private static String counted(String label, int count) {
    return "%s (%d)".formatted(label, count);
  }
}

package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.order.DaySales;
import dev.manish.dishpatch.order.DaySales.NotSent;
import dev.manish.dishpatch.order.DaySales.Part;
import dev.manish.dishpatch.order.DaySales.TakenOff;
import dev.manish.dishpatch.order.DaySales.Tips;
import dev.manish.dishpatch.printing.domain.Alignment;
import dev.manish.dishpatch.printing.domain.LineStyle;
import dev.manish.dishpatch.printing.domain.ReceiptFormats;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import dev.manish.dishpatch.shared.Money;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;

/** What a location sold on one day, on paper (KAN-496). */
final class DaySalesPage {

  private static final LineStyle TITLE =
      LineStyle.NORMAL.withBold().withTall().aligned(Alignment.CENTER);

  private static final LineStyle CENTER = LineStyle.NORMAL.aligned(Alignment.CENTER);
  private static final LineStyle BOLD = LineStyle.NORMAL.withBold();

  private final ReceiptWriter writer;
  private final Locale locale;

  private DaySalesPage(ReceiptWriter writer, Locale locale) {
    this.writer = writer;
    this.locale = locale;
  }

  /**
   * The page's lines.
   *
   * @param sales the day
   * @param locationName the location
   * @param zone its time zone
   * @param locale how it writes money and dates
   * @param writer lays the lines out for the printer
   * @return the lines
   */
  static List<ReceiptLine> lines(
      DaySales sales, String locationName, ZoneId zone, Locale locale, ReceiptWriter writer) {
    new DaySalesPage(writer, locale).write(sales, locationName, zone);
    return writer.lines();
  }

  private void write(DaySales sales, String locationName, ZoneId zone) {
    writer
        .line("SALES", TITLE)
        .wrap(locationName, CENTER)
        .wrap(
            sales
                .day()
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
            CENTER);
    sales.person().filter(name -> !name.isBlank()).ifPresent(name -> writer.wrap(name, CENTER));
    writer
        .wrap("As of %s".formatted(ReceiptFormats.time(sales.asOf(), zone)), CENTER)
        .rule('=')
        .row("Orders", "%d".formatted(sales.total().orders()), LineStyle.NORMAL)
        .row("Food and drink", money(sales.total().foodSales()), LineStyle.NORMAL)
        .row("Sales", money(sales.total().sales()), BOLD.withTall());
    if (sales.total().refunded().amount().signum() != 0) {
      writer.row("Refunded", "-%s".formatted(money(sales.total().refunded())), LineStyle.NORMAL);
    }
    heading("Ways to pay");
    sales.payments().forEach(way -> part(way.name().orElse(words(way.method())), way.part()));
    if (sales.person().isEmpty()) {
      heading("By person");
      sales
          .sellers()
          .forEach(seller ->
              part(
                  seller
                      .name()
                      .orElse(
                          seller.person().isPresent()
                              ? "Former staff"
                              : words(seller.channelName())),
                  seller.part()));
    }
    if (!sales.tips().isEmpty()) {
      heading("Tips by person");
      sales.tips().forEach(this::tips);
    }
    heading("By dish");
    sales
        .dishes()
        .forEach(dish ->
            writer.row(
                "%d x %s".formatted(dish.sold(), dish.name()),
                money(dish.foodSales()),
                LineStyle.NORMAL));
    if (!sales.takenOff().isEmpty()) {
      heading("Taken off after sending");
      sales.takenOff().forEach(off -> takenOff(off, zone));
    }
    if (!sales.notSent().isEmpty()) {
      heading("Cash taken, order not sent");
      sales.notSent().forEach(order -> notSent(order, zone));
    }
  }

  private void tips(Tips tips) {
    String name =
        tips.name().orElse(tips.person().isPresent() ? "Former staff" : words(tips.channelName()));
    writer.row(name, money(tips.total()), LineStyle.NORMAL);
    tips.cash()
        .ifPresent(cash ->
            writer.wrap(
                "  %s by card, %s in cash".formatted(money(tips.onOrders()), money(cash)),
                LineStyle.NORMAL));
  }

  private void takenOff(TakenOff off, ZoneId zone) {
    writer
        .row("%d x %s".formatted(off.quantity(), off.dish()), money(off.amount()), LineStyle.NORMAL)
        .wrap(
            "  %s, %s, %s"
                .formatted(
                    off.orderNumber(),
                    ReceiptFormats.time(off.at(), zone),
                    off.by().orElse("Former staff")),
            LineStyle.NORMAL)
        .wrap("  %s".formatted(off.reason()), LineStyle.NORMAL);
    off.approvedBy()
        .ifPresent(name -> writer.wrap("  Allowed by %s".formatted(name), LineStyle.NORMAL));
  }

  private void notSent(NotSent order, ZoneId zone) {
    writer
        .row(order.number(), money(order.cashTaken()), LineStyle.NORMAL)
        .wrap(
            "  %s, removed by %s"
                .formatted(
                    ReceiptFormats.time(order.takenAt(), zone), order.by().orElse("former staff")),
            LineStyle.NORMAL)
        .wrap("  %s".formatted(order.reason()), LineStyle.NORMAL);
  }

  private void heading(String title) {
    writer.rule('-').line(title, BOLD);
  }

  private void part(String label, Part part) {
    writer.row("%s (%d)".formatted(label, part.orders()), money(part.sales()), LineStyle.NORMAL);
  }

  /** A code as people read it: {@code CARD_AT_TILL} is "Card at till". */
  private static String words(String code) {
    String words = code.replace('_', ' ').toLowerCase(Locale.ROOT);
    return "%s%s".formatted(words.substring(0, 1).toUpperCase(Locale.ROOT), words.substring(1));
  }

  private String money(Money amount) {
    return ReceiptFormats.money(amount.amount(), amount.currency(), locale);
  }
}

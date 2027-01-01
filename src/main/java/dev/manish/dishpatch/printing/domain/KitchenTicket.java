package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.CustomerReceipt.upper;

import java.util.List;

/**
 * The kitchen ticket: what to make, large and easy to scan, with no prices. The due time and the
 * order's note come before the items, so the line reads them first.
 */
public final class KitchenTicket {

  private static final LineStyle BOLD = LineStyle.NORMAL.withBold();
  private static final LineStyle BOLD_TALL = BOLD.withTall();

  /** Static access only. */
  private KitchenTicket() {}

  /** The ticket's lines for one order and location. */
  public static List<ReceiptLine> lines(
      PrintableOrder order, PrintableStore store, ReceiptWriter writer) {
    List<PrintableItem> removed =
        order.change().map(PrintableOrder.Change::removed).orElse(List.of());
    return lines(order, store, new StationPart("", order.items(), List.of(), removed), writer);
  }

  /**
   * The lines of a ticket with only a part of the order (KAN-389): the station's name on top, then
   * the order as on the whole ticket, and what that station makes.
   *
   * @param order the order
   * @param store the location
   * @param part what to list
   * @param writer lays the lines out
   * @return the lines
   */
  public static List<ReceiptLine> lines(
      PrintableOrder order, PrintableStore store, StationPart part, ReceiptWriter writer) {
    writer.line(
        order.catering() ? "*** CATERING ***" : "*** KITCHEN ***",
        BOLD_TALL.aligned(Alignment.CENTER));
    if (!part.stationNames().isEmpty()) {
      writer.wrap(upper(part.stationNames()), BOLD_TALL.aligned(Alignment.CENTER));
    }
    writer
        .wrap(upper(store.name()), BOLD.aligned(Alignment.CENTER))
        .rule('=')
        .wrap("#" + order.orderNumber() + "  " + order.fulfillmentText(), BOLD_TALL)
        .line(
            "Placed "
                + ReceiptFormats.date(order.placedAt(), order.zone())
                + ", "
                + ReceiptFormats.time(order.placedAt(), order.zone())
                + ", "
                + order.channel());
    order
        .change()
        .ifPresent(change ->
            writer.wrap(
                "ORDER CHANGED " + ReceiptFormats.time(change.at(), order.zone()), BOLD_TALL));
    order
        .sentCourse()
        .ifPresent(course -> writer.wrap(upper(course) + ": MAKE NOW", BOLD_TALL.withInverted()));
    // The other stations' tickets say what changed. Without this, a cook may make it all again.
    if (order.change().isPresent() && !part.stationNames().isEmpty() && !part.isChanged()) {
      writer.wrap("SAME DISHES AS BEFORE", BOLD_TALL);
    }
    order.dueText().ifPresent(due -> writer.wrap(due, BOLD_TALL));
    order
        .guests()
        .ifPresent(guests -> writer.line(guests + (guests == 1 ? " GUEST" : " GUESTS"), BOLD));
    if (!order.customer().name().isBlank()) {
      writer.wrap("For: " + order.customer().name().strip(), LineStyle.NORMAL);
    }
    if (!order.notes().isBlank()) {
      writer.rule('-').line("ORDER NOTE:", BOLD).wrap(upper(order.notes()), BOLD_TALL);
    }
    writer.rule('-');
    items(part.items(), order, writer);
    for (StationPart.Stray stray : part.strays()) {
      writer.wrap(
          stray.stationName().map(name -> "NO PRINTER: " + upper(name)).orElse("NO STATION:"),
          BOLD);
      stray.items().forEach(item -> item(item, order.isBySeat(), writer));
    }
    if (!part.removed().isEmpty()) {
      writer.rule('-').line("DO NOT MAKE:", BOLD_TALL);
      part.removed().forEach(item -> item(item, false, writer));
    }
    if (!order.toCome().isEmpty()) {
      writer.rule('-').wrap("MORE TO COME: " + upper(order.toCome()), BOLD);
    } else if (order.sentCourse().isPresent()) {
      writer.rule('-').line("LAST COURSE", BOLD);
    }
    return writer.rule('=').lines();
  }

  /** The dishes, each course under its name; a ticket of one course says it on top. */
  private static void items(List<PrintableItem> items, PrintableOrder order, ReceiptWriter writer) {
    boolean courses = order.sentCourse().isEmpty();
    String course = "";
    for (PrintableItem item : items) {
      if (courses && !item.course().equals(course)) {
        course = item.course();
        writer.line("-- " + upper(course) + " --", BOLD_TALL.aligned(Alignment.CENTER));
      }
      item(item, order.isBySeat(), writer);
    }
  }

  private static void item(PrintableItem item, boolean bySeat, ReceiptWriter writer) {
    if (!item.change().isEmpty()) {
      writer.line("** " + item.change() + " **", BOLD);
    }
    String qty = item.quantity() + "x ";
    writer.wrap(upper(item.name()), BOLD_TALL, qty, " ".repeat(qty.length()));
    for (PrintableItem.AddOn addOn : item.addOns()) {
      writer.wrap(upper(addOn.name()), LineStyle.NORMAL, "   - ", "     ");
    }
    if (bySeat || item.seat().isPresent()) {
      writer.line("   " + CustomerReceipt.forWhom(item), BOLD);
    }
    if (!item.notes().isBlank()) {
      writer.wrap(upper(item.notes()), BOLD, "   NOTE: ", "         ");
    }
    writer.line("");
  }
}

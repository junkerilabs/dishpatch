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
    writer
        .line(
            order.catering() ? "*** CATERING ***" : "*** KITCHEN ***",
            BOLD_TALL.aligned(Alignment.CENTER))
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
    order.dueText().ifPresent(due -> writer.wrap(due, BOLD_TALL));
    if (!order.customer().name().isBlank()) {
      writer.wrap("For: " + order.customer().name().strip(), LineStyle.NORMAL);
    }
    if (!order.notes().isBlank()) {
      writer.rule('-').line("ORDER NOTE:", BOLD).wrap(upper(order.notes()), BOLD_TALL);
    }
    writer.rule('-');
    for (PrintableItem item : order.items()) {
      item(item, writer);
    }
    List<PrintableItem> removed =
        order.change().map(PrintableOrder.Change::removed).orElse(List.of());
    if (!removed.isEmpty()) {
      writer.rule('-').line("DO NOT MAKE:", BOLD_TALL);
      removed.forEach(item -> item(item, writer));
    }
    return writer.rule('=').lines();
  }

  private static void item(PrintableItem item, ReceiptWriter writer) {
    if (!item.change().isEmpty()) {
      writer.line("** " + item.change() + " **", BOLD);
    }
    String qty = item.quantity() + "x ";
    writer.wrap(upper(item.name()), BOLD_TALL, qty, " ".repeat(qty.length()));
    for (PrintableItem.AddOn addOn : item.addOns()) {
      writer.wrap(upper(addOn.name()), LineStyle.NORMAL, "   - ", "     ");
    }
    if (!item.notes().isBlank()) {
      writer.wrap(upper(item.notes()), BOLD, "   NOTE: ", "         ");
    }
    writer.line("");
  }
}

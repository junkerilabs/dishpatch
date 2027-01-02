package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.ReceiptSection.ADD_ON_PRICES;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.CUSTOMER_PHONE;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.DELIVERY_ADDRESS;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.DUE_TIME;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.ITEM_NOTES;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.ITEM_PRICES;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.ORDER_NOTES;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.PAYMENT_STAMP;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.PLACED_TIME;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.STORE_ADDRESS;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.STORE_PHONE;
import static dev.manish.dishpatch.printing.domain.ReceiptSection.TOTALS_BREAKDOWN;

import dev.manish.dishpatch.printing.domain.PrintableItem.AddOn;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Delivery;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Paid;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Totals;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The customer receipt, laid out like the order slips restaurants know from the delivery services'
 * tablets: what staff look for (the number, the name, the time, the dishes) is double width.
 *
 * <pre>
 *              M A K A L U   P I Z Z A              (double height)
 *                     123 Main St
 *                 Allentown, PA 18101
 *                    (484) 753-2984
 *
 *    ONLINE       DELIVERY                          (double size, white on black)
 *
 *   ORDER #       : ORDER-00002                     (values in double width)
 *   CUSTOMER NAME : JAMES D.
 *   DELIVERY TIME : Oct 13 9:57 PM
 *   ORDERED       : TUE, Oct 13, 9:27 PM
 *   PAYMENT       : Paid online
 *                PAID (DO NOT CHARGE)               (double height, white on black)
 *   ------------------------------------------------
 *   MENU ITEMS                                   AMT
 *   ------------------------------------------------
 *   2  Chicken Momo                                 (double width)
 *         Extras: Extra sauce (+0.50)
 *         Note: no cilantro
 *         2 x 9.00                            18.00
 *   ------------------------------------------------
 *   2 ITEMS              Subtotal       :      18.00
 *                        Tax            :       1.08
 *                        ---------------------------
 *   TOTAL             19.08                         (double size)
 * </pre>
 */
public final class CustomerReceipt {

  private static final LineStyle NORMAL = LineStyle.NORMAL;
  private static final LineStyle CENTER = NORMAL.aligned(Alignment.CENTER);
  private static final LineStyle BOLD = NORMAL.withBold();
  private static final LineStyle BIG = BOLD.withTall().withWide();
  private static final LineStyle BANNER = CENTER.withBold().withTall();

  /** Holds the longest label, "CUSTOMER NAME". */
  private static final String LABEL = "%-13s : ";

  /** The width of the label in {@link #sum}. */
  private static final int LABEL_COLUMNS = 14;

  /** The width of {@link #sum}. */
  private static final int SUM_COLUMNS = 27;

  private static final String INDENT = " ".repeat(6);

  /** Static access only. */
  private CustomerReceipt() {}

  /** The receipt's lines for one order, location and set of options. */
  public static List<ReceiptLine> lines(
      PrintableOrder order, PrintableStore store, ReceiptOptions options, ReceiptWriter writer) {
    header(writer, store, options);
    bar(writer, order);
    writer.line("");
    fields(writer, order, options);
    if (options.shows(PAYMENT_STAMP)) {
      stamp(writer, order);
    }
    if (order.fulfillment() == Fulfillment.DELIVERY) {
      delivery(writer, order.delivery(), options);
    }
    if (options.shows(ORDER_NOTES) && !order.notes().isBlank()) {
      writer.line("").line("CUSTOMER NOTES:").wrap(order.notes(), BOLD);
    }
    items(writer, order, options);
    totals(writer, order, options);
    if (!options.footerText().isBlank()) {
      writer.line("").wrap(options.footerText(), CENTER);
    }
    return writer.lines();
  }

  /** The location's name in spaced capitals, then its address, phone, website and header text. */
  private static void header(ReceiptWriter writer, PrintableStore store, ReceiptOptions options) {
    String name = writer.printable(upper(store.name()));
    String spaced = String.join(" ", name.split(""));
    writer.wrap(spaced.length() <= writer.columns(BANNER) ? spaced : name, BANNER);
    if (options.shows(STORE_ADDRESS)) {
      store.addressLines().forEach(line -> writer.wrap(line, CENTER));
    }
    if (options.shows(STORE_PHONE) && !store.phone().isEmpty()) {
      writer.line(ReceiptFormats.phone(store.phone()), CENTER);
    }
    if (!store.website().isEmpty()) {
      writer.line(store.website(), CENTER);
    }
    if (!options.headerText().isBlank()) {
      writer.wrap(options.headerText(), CENTER);
    }
    writer.line("");
  }

  /** One black bar: where the order is from on the left, the kind of order on the right. */
  private static void bar(ReceiptWriter writer, PrintableOrder order) {
    String kind = (order.catering() ? "CATERING " : "") + order.fulfillment().printed();
    String source =
        switch (order.channel()) {
          case "till" -> "";
          case "website" -> "ONLINE";
          default -> writer.printable(upper(order.channel()));
        };
    int needed = source.length() + kind.length() + 3;
    LineStyle style =
        Stream.of(BIG, BOLD.withTall())
            .filter(size -> needed <= writer.columns(size))
            .findFirst()
            .orElse(BOLD)
            .withInverted();
    if (source.isEmpty()) {
      writer.bar(kind, style);
    } else {
      int between = Math.max(writer.columns(style) - needed + 1, 1);
      writer.line(" " + source + " ".repeat(between) + kind + " ", style);
    }
  }

  /** Who, when and which order. */
  private static void fields(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    big(writer, "ORDER #", List.of(order.orderNumber()));
    big(writer, "TABLE / NAME", List.of(upper(order.label())));
    order.guests().ifPresent(guests -> writer.line(LABEL.formatted("GUESTS") + guests));
    big(writer, "CUSTOMER NAME", List.of(upper(shownName(order, options))));
    boolean delivery = order.fulfillment() == Fulfillment.DELIVERY;
    // A delivery's phone belongs to its address: a location that hides one hides both.
    if (options.shows(CUSTOMER_PHONE)
        && (!delivery || options.shows(DELIVERY_ADDRESS))
        && !order.customer().phone().isEmpty()) {
      writer.line(LABEL.formatted("PHONE") + ReceiptFormats.phone(order.customer().phone()));
    }
    if (options.shows(DUE_TIME)) {
      String label =
          switch (order.fulfillment()) {
            case PICKUP -> "PICKUP TIME";
            case DELIVERY -> "DELIVERY TIME";
            case FOR_HERE -> "READY BY";
          };
      switch (order.due()) {
        case DueTime.At at -> big(writer, label, ReceiptFormats.moment(at.time(), order.zone()));
        case DueTime.InMinutes estimate ->
            big(writer, label, List.of("~%d MIN".formatted(estimate.minutes())));
        case DueTime.Unknown unknown -> {
          // Nothing to print.
        }
      }
    }
    if (options.shows(PLACED_TIME)) {
      writer.line(
          LABEL.formatted("ORDERED")
              + ReceiptFormats.moment(order.placedAt(), order.zone()).getFirst());
    }
    if (options.shows(PAYMENT_STAMP) && !order.paidWith().isEmpty()) {
      writer.line(LABEL.formatted("PAYMENT") + order.paidWith());
    }
  }

  /**
   * A label and its value in double width: the first way of saying it that fits after the label. A
   * value too long for that goes under its label, as wide as the paper.
   */
  private static void big(ReceiptWriter writer, String label, List<String> ways) {
    List<String> printed = ways.stream().map(writer::printable).toList();
    if (printed.getFirst().isBlank()) {
      return;
    }
    String head = LABEL.formatted(label);
    LineStyle style = BOLD.withWide();
    int room = (writer.columns(NORMAL) - head.length()) / 2;
    printed.stream()
        .filter(way -> way.length() <= room)
        .findFirst()
        .ifPresentOrElse(
            way -> writer.value(head, way),
            () -> writer.line(label + ":").wrap(printed.getFirst(), style));
  }

  /** The customer's name as the location chose to print it; empty for an anonymous order. */
  private static String shownName(PrintableOrder order, ReceiptOptions options) {
    String name = order.customer().name().strip();
    return name.isEmpty() || options.fullCustomerName() ? name : ReceiptFormats.shortName(name);
  }

  /** Tells staff whether to take money: white on black when they must not. */
  private static void stamp(ReceiptWriter writer, PrintableOrder order) {
    PaymentState state = order.paymentState();
    String text =
        switch (state) {
          case PAID -> " PAID (DO NOT CHARGE) ";
          case REFUNDED -> " REFUNDED (DO NOT CHARGE) ";
          case PENDING -> "PAYMENT PENDING - CHECK BEFORE HANDOFF";
          case COLLECT_CASH -> {
            BigDecimal due = order.payments().due();
            boolean partPaid = due.signum() > 0;
            yield (partPaid ? "PART PAID - COLLECT " : "NOT PAID - COLLECT ")
                + ReceiptFormats.money(
                    partPaid ? due : order.totals().total(), order.currency(), order.locale());
          }
        };
    boolean settled = state == PaymentState.PAID || state == PaymentState.REFUNDED;
    writer.line(text, settled ? BANNER.withInverted() : BANNER);
  }

  /**
   * Where a delivery goes, how the driver hands it over and the customer's note for them. The note
   * belongs to the address (a gate code, a floor), so a location that hides the address hides it
   * too.
   */
  private static void delivery(ReceiptWriter writer, Delivery delivery, ReceiptOptions options) {
    if (options.shows(DELIVERY_ADDRESS)
        && !(delivery.addressLines().isEmpty() && delivery.driverNote().isBlank())) {
      writer.line("").line("DELIVER TO:");
      delivery.addressLines().forEach(line -> writer.wrap(line, BOLD));
      if (!delivery.driverNote().isBlank()) {
        writer.wrap(delivery.driverNote(), NORMAL, "Driver: ", "        ");
      }
    }
    if (delivery.dropoff() != Dropoff.UNSPECIFIED) {
      writer.line("DROP-OFF: %s".formatted(dropoffText(delivery.dropoff())), BOLD);
    }
  }

  /** Each dish with its choices and note under it, then its amount. */
  private static void items(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    boolean prices = options.shows(ITEM_PRICES);
    int width = writer.columns(NORMAL);
    LineStyle dish = options.largeItems() ? BIG : BOLD.withWide();
    writer.rule('-').row("MENU ITEMS", prices ? "AMT" : "", BOLD).rule('-');
    boolean first = true;
    String whose = "";
    for (PrintableItem item : bySeat(order)) {
      if (!first) {
        writer.line("");
      }
      first = false;
      if (order.isBySeat() && !whose.equals(forWhom(item))) {
        whose = forWhom(item);
        writer.line(whose, BOLD);
      }
      String quantity = "%-2d ".formatted(item.quantity());
      writer.wrap(item.name(), dish, quantity, " ".repeat(quantity.length()));
      for (AddOn addOn : item.addOns()) {
        String group = addOn.group().isBlank() ? "" : addOn.group() + ": ";
        boolean priced = prices && options.shows(ADD_ON_PRICES) && addOn.unitPrice().signum() > 0;
        String price = priced ? " (+" + amount(order, addOn.unitPrice()) + ")" : "";
        writer.wrap(group + addOn.name() + price, NORMAL, INDENT, INDENT);
      }
      if (options.shows(ITEM_NOTES) && !item.notes().isBlank()) {
        writer.wrap("Note: " + item.notes(), NORMAL, INDENT, INDENT);
      }
      if (prices) {
        String total =
            amount(order, item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())));
        String each =
            item.quantity() > 1
                ? INDENT + item.quantity() + " x " + amount(order, item.unitPrice())
                : "";
        writer.value(padded(each, width - 2 * total.length()), total);
        if (item.off().amount().signum() > 0) {
          String off = amount(order, item.off().amount().negate());
          String words = writer.printable(INDENT + item.off().words());
          writer.line(padded(words, width - off.length()) + off);
        }
      }
    }
    writer.rule('-');
  }

  /** The dishes that guests share first, then each guest's; as ordered when none has a seat. */
  private static List<PrintableItem> bySeat(PrintableOrder order) {
    return order.items().stream()
        .sorted(Comparator.comparing(item -> item.seat().orElse(0)))
        .toList();
  }

  /** Whose dish it is at a table. */
  static String forWhom(PrintableItem item) {
    return item.seat().map(seat -> "SEAT " + seat).orElse("FOR EVERYONE");
  }

  /** The item count, the optional breakdown, the total, several payments and any refund. */
  private static void totals(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    Totals totals = order.totals();
    int indent = writer.columns(NORMAL) - SUM_COLUMNS;
    int count = order.itemCount();
    String items = count + (count == 1 ? " ITEM" : " ITEMS");
    if (options.shows(TOTALS_BREAKDOWN)) {
      writer.line(padded(items, indent) + sum(order, "Subtotal", totals.subtotal()));
      optional(writer, order, "Discount", totals.discount().negate());
      optional(writer, order, "Delivery fee", totals.deliveryFee());
      optional(writer, order, "Restaurant fee", totals.restaurantFee());
      optional(writer, order, "Service charge", totals.serviceCharge());
      optional(writer, order, "Service fee", totals.serviceFee());
      optional(writer, order, "Card surcharge", totals.creditCardSurcharge());
      if (totals.taxExempt().isEmpty()) {
        optional(writer, order, "Tax", totals.tax());
      } else {
        writer.line(" ".repeat(indent) + sum(order, "Tax exempt", totals.tax()));
      }
      optional(writer, order, "Tip", totals.tip());
      writer.line(" ".repeat(indent) + "-".repeat(SUM_COLUMNS));
    } else {
      writer.line(items, BOLD);
    }
    writer.row("TOTAL", amount(order, totals.total()), BIG);
    for (String reward : totals.rewards()) {
      writer.wrap(reward, NORMAL, "", INDENT);
    }
    if (!totals.taxExempt().isEmpty()) {
      writer.wrap("Tax exempt: " + totals.taxExempt(), NORMAL, "", INDENT);
    }
    for (Paid paid : order.payments().paid()) {
      String way = writer.printable(paid.way());
      writer.line(
          " ".repeat(indent)
              + sum(order, way.substring(0, Math.min(way.length(), LABEL_COLUMNS)), paid.amount()));
      paid.leftOnCard()
          .ifPresent(left -> writer.line(" ".repeat(indent) + sum(order, "Left on card", left)));
      if (!paid.application().isEmpty()) {
        writer.wrap(paid.application(), NORMAL);
      }
    }
    if (order.payments().due().signum() > 0) {
      writer.line(" ".repeat(indent) + sum(order, "Left to pay", order.payments().due()), BOLD);
    }
    if (totals.refunded().signum() > 0) {
      writer.line(" ".repeat(indent) + sum(order, "Refunded", totals.refunded().negate()), BOLD);
    }
  }

  /** A breakdown line, printed only when its amount is not zero. */
  private static void optional(
      ReceiptWriter writer, PrintableOrder order, String label, BigDecimal amount) {
    if (amount.signum() != 0) {
      writer.line(" ".repeat(writer.columns(NORMAL) - SUM_COLUMNS) + sum(order, label, amount));
    }
  }

  /**
   * Holds the longest labels, "Restaurant fee" and "Service charge", and an amount of 999,999.99.
   */
  private static String sum(PrintableOrder order, String label, BigDecimal amount) {
    return "%-14s : %10s".formatted(label, amount(order, amount));
  }

  private static String padded(String text, int width) {
    return text + " ".repeat(Math.max(width - text.length(), 0));
  }

  /** The drop-off instruction as it prints; empty when the customer did not say. */
  static String dropoffText(Dropoff dropoff) {
    return switch (dropoff) {
      case LEAVE_AT_DOOR -> "LEAVE AT DOOR";
      case HAND_TO_CUSTOMER -> "HAND TO CUSTOMER";
      case UNSPECIFIED -> "";
    };
  }

  /** An amount in the order's locale, without its currency. */
  private static String amount(PrintableOrder order, BigDecimal amount) {
    return ReceiptFormats.amount(amount, order.currency(), order.locale());
  }

  /** Upper case without locale surprises, such as the Turkish dotless i. */
  static String upper(String text) {
    return text.toUpperCase(Locale.ROOT);
  }
}

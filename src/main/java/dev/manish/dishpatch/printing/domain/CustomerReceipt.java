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
import dev.manish.dishpatch.printing.domain.PrintableOrder.Totals;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The customer receipt, laid out like a delivery-app ticket.
 *
 * <pre>
 *                   MAKALU PIZZA
 *        123 Main St, Allentown, PA 18101
 *                  (484) 753-2984
 *   ============================================
 *                   ** DELIVERY **          (double size)
 *                   #ORDER-00002            (double size)
 *           JAMES D.  -  Oct 13, 9:27 PM
 *   ============================================
 *    READY BY 9:57 PM
 *   --------------------------------------------
 *    1x FRIED CALAMARI                    $12.95
 *    2x CHICKEN MOMO                      $17.00
 *          + Extra sauce                   $1.00
 *          NOTE: no cilantro
 *   --------------------------------------------
 *    3 ITEMS
 *    TOTAL                                $33.70  (double height)
 *   ============================================
 *              PAID - DO NOT CHARGE             (white on black)
 * </pre>
 */
public final class CustomerReceipt {

  private static final LineStyle CENTER = LineStyle.NORMAL.aligned(Alignment.CENTER);
  private static final LineStyle BOLD = LineStyle.NORMAL.withBold();
  private static final LineStyle BIG = CENTER.withBold().withTall().withWide();

  /** Static access only. */
  private CustomerReceipt() {}

  /** The receipt's lines for one order, location and set of options. */
  public static List<ReceiptLine> lines(
      PrintableOrder order, PrintableStore store, ReceiptOptions options, ReceiptWriter writer) {
    header(writer, store, options);
    writer.rule('=');
    title(writer, order, options);
    writer.rule('=');
    if (options.shows(DUE_TIME)) {
      order.dueText().ifPresent(due -> writer.line(" " + due, BOLD).rule('-'));
    }
    contact(writer, order, options);
    if (options.shows(ORDER_NOTES) && !order.notes().isBlank()) {
      writer.wrap(order.notes(), BOLD, " NOTE: ", "       ").rule('-');
    }
    items(writer, order, options);
    writer.rule('-');
    totals(writer, order, options);
    writer.rule('=');
    if (options.shows(PAYMENT_STAMP)) {
      writer.bar(stamp(order), BOLD.withInverted()).rule('=');
    }
    writer.line("").wrap(thanks(order, options), CENTER);
    return writer.lines();
  }

  /** The location's name, address, phone, website and header text, centred. */
  private static void header(ReceiptWriter writer, PrintableStore store, ReceiptOptions options) {
    writer.wrap(upper(store.name()), CENTER.withBold().withTall());
    if (options.shows(STORE_ADDRESS) && !store.addressLines().isEmpty()) {
      writer.wrap(String.join(", ", store.addressLines()), CENTER);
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
  }

  /** Fulfillment and order number in large print, then who and when. */
  private static void title(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    if (order.catering()) {
      writer.line("CATERING", BIG);
    }
    writer.line("** " + order.fulfillment().printed() + " **", BIG);
    if (!order.label().isBlank()) {
      writer.wrap(upper(order.label()), CENTER.withBold().withTall());
    }
    String number = writer.printable("#" + order.orderNumber());
    writer.line(
        number, number.length() <= writer.columns(BIG) ? BIG : CENTER.withBold().withTall());
    String who = upper(shownName(order, options));
    String placed =
        options.shows(PLACED_TIME)
            ? ReceiptFormats.date(order.placedAt(), order.zone())
                + ", "
                + ReceiptFormats.time(order.placedAt(), order.zone())
            : "";
    String byline = joinNonEmpty("  ·  ", who, placed);
    if (!byline.isEmpty()) {
      writer.wrap(byline, CENTER);
    }
  }

  /** The customer's name as the location chose to print it; empty for an anonymous order. */
  private static String shownName(PrintableOrder order, ReceiptOptions options) {
    String name = order.customer().name().strip();
    return name.isEmpty() || options.fullCustomerName() ? name : ReceiptFormats.shortName(name);
  }

  /** Delivery address and contact, or the customer's phone for a pickup, then drop-off. */
  private static void contact(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    boolean delivery = order.fulfillment() == Fulfillment.DELIVERY;
    String phone =
        options.shows(CUSTOMER_PHONE) && !order.customer().phone().isEmpty()
            ? ReceiptFormats.phone(order.customer().phone())
            : "";
    String contact = joinNonEmpty(" · ", shownName(order, options), phone);
    List<String> address = order.delivery().addressLines();
    if (delivery && options.shows(DELIVERY_ADDRESS) && (!address.isEmpty() || !contact.isEmpty())) {
      writer.line(" DELIVER TO", BOLD);
      if (!contact.isEmpty()) {
        writer.wrap(contact, LineStyle.NORMAL, " ", " ");
      }
      if (!address.isEmpty()) {
        writer.wrap(String.join(", ", address), LineStyle.NORMAL, " ", " ");
      }
      writer.rule('-');
    } else if (!delivery && !phone.isEmpty()) {
      writer.line(" CUSTOMER", BOLD).wrap(contact, LineStyle.NORMAL, " ", " ").rule('-');
    }
    if (delivery) {
      dropoff(writer, order.delivery(), options);
    }
  }

  /**
   * How the driver hands the order over and the customer's note for them. The note belongs to the
   * address (a gate code, a floor), so a location that hides the address hides it too.
   */
  private static void dropoff(ReceiptWriter writer, Delivery delivery, ReceiptOptions options) {
    boolean handover = delivery.dropoff() != Dropoff.UNSPECIFIED;
    boolean note = options.shows(DELIVERY_ADDRESS) && !delivery.driverNote().isBlank();
    if (handover) {
      writer.line(" DROP-OFF: %s".formatted(dropoffText(delivery.dropoff())), BOLD);
    }
    if (note) {
      writer.wrap(delivery.driverNote(), LineStyle.NORMAL, " DRIVER: ", "         ");
    }
    if (handover || note) {
      writer.rule('-');
    }
  }

  /** Each item with its quantity and price, then its add-ons and note. */
  private static void items(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    LineStyle itemStyle = options.largeItems() ? BOLD.withTall() : BOLD;
    boolean prices = options.shows(ITEM_PRICES);
    for (PrintableItem item : order.items()) {
      List<AddOn> split = options.shows(ADD_ON_PRICES) ? pricedAddOns(item) : List.of();
      BigDecimal unit = item.unitPrice().subtract(sum(split));
      BigDecimal quantity = BigDecimal.valueOf(item.quantity());
      String qty = item.quantity() + "x ";
      writer.row(
          " " + qty + upper(item.name()),
          prices ? money(order, unit.multiply(quantity)) : "",
          itemStyle,
          " ".repeat(1 + qty.length()));
      for (AddOn addOn : item.addOns()) {
        String price =
            prices && split.contains(addOn)
                ? money(order, addOn.unitPrice().multiply(quantity))
                : "";
        writer.row("      + " + addOn.name(), price, LineStyle.NORMAL, "        ");
      }
      if (options.shows(ITEM_NOTES) && !item.notes().isBlank()) {
        writer.wrap(item.notes(), LineStyle.NORMAL, "      NOTE: ", "            ");
      }
    }
  }

  /**
   * The add-ons whose price prints on its own line. The unit price already includes them, so the
   * item line then carries only the base price and the column still adds up. Inconsistent data
   * (add-ons worth more than the item) prints the plain item price instead.
   */
  private static List<AddOn> pricedAddOns(PrintableItem item) {
    List<AddOn> priced = item.addOns().stream().filter(a -> a.unitPrice().signum() > 0).toList();
    return item.unitPrice().compareTo(sum(priced)) >= 0 ? priced : List.of();
  }

  /** What the add-ons add to one item. */
  private static BigDecimal sum(List<AddOn> addOns) {
    return addOns.stream().map(AddOn::unitPrice).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /** Item count, the optional breakdown, the total and any refund. */
  private static void totals(ReceiptWriter writer, PrintableOrder order, ReceiptOptions options) {
    int count = order.itemCount();
    writer.line(" " + count + (count == 1 ? " ITEM" : " ITEMS"));
    Totals totals = order.totals();
    if (options.shows(TOTALS_BREAKDOWN)) {
      writer.row(" Subtotal", money(order, totals.subtotal()), LineStyle.NORMAL);
      optionalRow(writer, order, " Delivery fee", totals.deliveryFee(), false);
      optionalRow(writer, order, " Restaurant fee", totals.restaurantFee(), false);
      optionalRow(writer, order, " Service fee", totals.serviceFee(), false);
      optionalRow(writer, order, " Credit card surcharge", totals.creditCardSurcharge(), false);
      optionalRow(writer, order, " Tax", totals.tax(), false);
      optionalRow(writer, order, " Discount", totals.discount(), true);
      optionalRow(writer, order, " Tip", totals.tip(), false);
    }
    writer.row(" TOTAL", money(order, totals.total()), BOLD.withTall());
    if (totals.refunded().signum() > 0) {
      writer.row(" REFUNDED", "-" + money(order, totals.refunded()), BOLD);
    }
  }

  /** A breakdown line, printed only when its amount is not zero. */
  private static void optionalRow(
      ReceiptWriter writer, PrintableOrder order, String label, BigDecimal amount, boolean minus) {
    if (amount.signum() != 0) {
      writer.row(label, (minus ? "-" : "") + money(order, amount), LineStyle.NORMAL);
    }
  }

  /** The payment bar, telling staff whether to take money. */
  private static String stamp(PrintableOrder order) {
    return switch (order.paymentState()) {
      case PAID -> "PAID - DO NOT CHARGE";
      case COLLECT_CASH -> "COLLECT " + money(order, order.totals().total()) + " CASH";
      case PENDING -> "PAYMENT PENDING - CHECK BEFORE HANDOFF";
      case REFUNDED -> "REFUNDED - DO NOT CHARGE";
    };
  }

  /** The location's footer text, or a thank-you with the customer's first name. */
  private static String thanks(PrintableOrder order, ReceiptOptions options) {
    if (!options.footerText().isBlank()) {
      return options.footerText();
    }
    String name = order.customer().name();
    return name.isBlank()
        ? "Thank you for your order!"
        : "Thank you for your order, " + ReceiptFormats.firstName(name) + "!";
  }

  /** The drop-off instruction as it prints; empty when the customer did not say. */
  static String dropoffText(Dropoff dropoff) {
    return switch (dropoff) {
      case LEAVE_AT_DOOR -> "LEAVE AT DOOR";
      case HAND_TO_CUSTOMER -> "HAND TO CUSTOMER";
      case UNSPECIFIED -> "";
    };
  }

  /** An amount in the order's currency and locale. */
  private static String money(PrintableOrder order, BigDecimal amount) {
    return ReceiptFormats.money(amount, order.currency(), order.locale());
  }

  /** Upper case without locale surprises, such as the Turkish dotless i. */
  static String upper(String text) {
    return text.toUpperCase(Locale.ROOT);
  }

  /** The parts that are not empty, joined. */
  private static String joinNonEmpty(String separator, String... parts) {
    return Stream.of(parts).filter(p -> !p.isEmpty()).collect(Collectors.joining(separator));
  }
}

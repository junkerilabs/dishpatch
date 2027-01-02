package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.menu.DiningRooms.Course;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.TillMoney;
import dev.manish.dishpatch.printing.domain.Dropoff;
import dev.manish.dishpatch.printing.domain.DueTime;
import dev.manish.dishpatch.printing.domain.Fulfillment;
import dev.manish.dishpatch.printing.domain.PaymentState;
import dev.manish.dishpatch.printing.domain.PrintableItem;
import dev.manish.dishpatch.printing.domain.PrintableOrder;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Turns an order, as the order module shows it, into the document that kitchen tickets and receipts
 * print (KAN-137). The templates use only the document, so they can be tested without orders or a
 * database.
 */
public final class OrderDocuments {

  /** What stands before the digits of a card whose brand leaves no room for them. */
  private static final Pattern LONG_BRAND = Pattern.compile("^.{10,} ");

  /** Static access only. */
  private OrderDocuments() {}

  /**
   * The printable document for one order.
   *
   * @param order the order as stored when it was placed
   * @param customerName who ordered, or empty once they deleted their account; nothing about them
   *     prints then
   * @param paymentMethod how the order is paid, in the order module's words, or empty
   * @param tillMoney how it was paid at tills, or empty when no till took anything
   * @param zone the location's time zone, for every printed time
   * @param locale how the location writes numbers and money
   * @param due when the order should be ready, or {@link DueTime.Unknown}
   * @return the document
   */
  public static PrintableOrder from(
      OrderView order,
      Optional<String> customerName,
      Optional<String> paymentMethod,
      Optional<TillMoney> tillMoney,
      ZoneId zone,
      Locale locale,
      DueTime due) {
    OrderView.Totals totals = order.totals();
    return new PrintableOrder(
        order.orderNumber(),
        fulfillment(order),
        label(order),
        order.catering(),
        order.source().channelName(),
        order.placedAt(),
        due,
        zone,
        locale,
        totals.total().currency(),
        customer(order, customerName),
        delivery(order),
        order.lines().stream().map(OrderDocuments::item).toList(),
        new PrintableOrder.Totals(
            amount(totals.subtotal()),
            amount(totals.deliveryFee()),
            amount(totals.restaurantFee()),
            amount(totals.serviceFee()),
            amount(totals.creditCardSurcharge()),
            amount(totals.tax()),
            amount(totals.discount()),
            amount(totals.tip()),
            amount(totals.total()),
            amount(totals.refunded()),
            amount(totals.serviceCharge()),
            totals
                .taxExemption()
                .map(exempt -> "%s, No. %s".formatted(exempt.name(), exempt.number()))
                .orElse(""),
            // What is off a dish stands with it.
            Stream.concat(
                    totals.automatic().stream()
                        .filter(OrderView.AutomaticOff::wholeOrder)
                        .map(off ->
                            "%s: %s off".formatted(off.name(), off.amount().toPlainString())),
                    totals.rewards().stream()
                        .map(off ->
                            "%s: %s off"
                                .formatted(off.label(), off.amount().amount().toPlainString())))
                .toList()),
        paymentState(order.payment()),
        paymentMethod.map(method -> paidWith(method, order.payment())).orElse(""),
        payments(tillMoney),
        order.specialInstructions(),
        order
            .lastChange()
            .map(change ->
                new PrintableOrder.Change(
                    change.at(), change.removed().stream().map(OrderDocuments::item).toList())),
        order.seating().guests(),
        Optional.empty(),
        "");
  }

  /**
   * What staff send to the kitchen later, course by course.
   *
   * @param order the whole order
   * @return such as "3 starters, 4 mains", or empty
   */
  static String toCome(OrderView order) {
    return order.lines().stream()
        .filter(line -> line.service().held())
        .sorted(Comparator.comparingInt(line -> line.service().course().orElseThrow().number()))
        .collect(
            Collectors.groupingBy(
                line -> line.service().course().orElseThrow().name(),
                LinkedHashMap::new,
                Collectors.summingInt(OrderView.Line::quantity)))
        .entrySet()
        .stream()
        .map(course -> course.getValue() + " " + course.getKey().toLowerCase(Locale.ROOT))
        .collect(Collectors.joining(", "));
  }

  /** The table, and what staff typed beside it: the kitchen and the runner need both. */
  private static String label(OrderView order) {
    return Stream.concat(order.seating().tableLabel().stream(), order.label().stream())
        .distinct()
        .collect(Collectors.joining(", "));
  }

  /**
   * The receipt of one guest, where several paid an order. Guests who paid for dishes see theirs,
   * with their share of the tax and the fees; those who paid an amount see the whole order and what
   * they paid.
   *
   * @param whole the document for the whole order
   * @param order the order
   * @param paid the guest's payment
   * @return the document
   */
  static PrintableOrder ofPayment(PrintableOrder whole, OrderView order, TillMoney.Paid paid) {
    OrderTender tender = paid.tender();
    PrintableOrder.Paid own = printable(paid);
    List<PrintableItem> dishes =
        order.lines().stream()
            .filter(line -> tender.items().containsKey(line.id()))
            .map(line -> item(line).times(Math.min(tender.items().get(line.id()), line.quantity())))
            .toList();
    return whole.forGuest(
        dishes,
        dishes.isEmpty() ? whole.totals() : share(whole, dishes, tender, own.amount()),
        tender.left().amount().signum() == 0 ? PaymentState.REFUNDED : PaymentState.PAID,
        own);
  }

  /**
   * A guest's part of each amount, in proportion to their dishes, as the payment was worked out.
   * What came off single dishes is with whoever pays for them. The last amount takes the cents that
   * rounding leaves, so they add up to what the guest paid.
   */
  private static PrintableOrder.Totals share(
      PrintableOrder whole, List<PrintableItem> dishes, OrderTender tender, BigDecimal paid) {
    final PrintableOrder.Totals order = whole.totals();
    BigDecimal off = off(dishes);
    BigDecimal allOff = off(whole.items());
    // What the dishes cost, and all of the order's, before what came off the whole order.
    BigDecimal cost = sum(dishes, PrintableItem::total);
    BigDecimal allCost = order.subtotal().subtract(allOff);
    BigDecimal tip = amount(tender.tip());
    BigDecimal[] parts = {
      allOff.subtract(order.discount()),
      order.deliveryFee(),
      order.restaurantFee(),
      order.serviceFee(),
      order.creditCardSurcharge(),
      order.serviceCharge(),
      order.tax()
    };
    BigDecimal rest = paid.subtract(tip).subtract(cost);
    int last = -1;
    for (int part = 0; part < parts.length; part++) {
      if (parts[part].signum() != 0 && allCost.signum() > 0) {
        parts[part] =
            parts[part].multiply(cost).divide(allCost, paid.scale(), RoundingMode.HALF_UP);
        rest = rest.subtract(parts[part]);
        last = part;
      }
    }
    if (last >= 0) {
      parts[last] = parts[last].add(rest);
    }
    return new PrintableOrder.Totals(
        cost.add(off),
        parts[1],
        parts[2],
        parts[3],
        parts[4],
        parts[6],
        off.subtract(parts[0]),
        tip,
        paid,
        BigDecimal.ZERO,
        parts[5],
        order.taxExempt(),
        order.rewards());
  }

  private static BigDecimal off(List<PrintableItem> items) {
    return sum(items, item -> item.off().amount());
  }

  private static BigDecimal sum(
      List<PrintableItem> items, Function<PrintableItem, BigDecimal> amount) {
    return items.stream().map(amount).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static Fulfillment fulfillment(OrderView order) {
    if (order.isDelivery()) {
      return Fulfillment.DELIVERY;
    }
    return order.isForHere() ? Fulfillment.FOR_HERE : Fulfillment.PICKUP;
  }

  /** Who ordered, with the phone number a guest gave for this order. */
  private static PrintableOrder.Customer customer(OrderView order, Optional<String> name) {
    String phone =
        order.guest().filter(guest -> !guest.isErased()).flatMap(OrderView.Guest::phone).orElse("");
    return new PrintableOrder.Customer(name.orElse(""), phone);
  }

  /** The address in printed lines, with the driver's note; none for pickup. */
  private static PrintableOrder.Delivery delivery(OrderView order) {
    return order
        .deliveryAddress()
        .map(address -> {
          List<String> lines = new ArrayList<>();
          lines.add(address.line1());
          if (!address.line2().isBlank()) {
            lines.add(address.line2());
          }
          lines.add("%s, %s %s".formatted(address.city(), address.region(), address.postalCode()));
          return new PrintableOrder.Delivery(lines, Dropoff.UNSPECIFIED, address.instructions());
        })
        .orElse(PrintableOrder.Delivery.NONE);
  }

  /**
   * One line as it prints.
   *
   * @param line the order line
   * @return the item
   */
  static PrintableItem item(OrderView.Line line) {
    return new PrintableItem(
        line.itemName(),
        line.quantity(),
        line.unitPrice(),
        line.counted().stream()
            .map(modifier ->
                new PrintableItem.AddOn(
                    modifier.groupName(), modifier.choiceName(), modifier.priceDelta()))
            .toList(),
        line.specialInstructions(),
        line.change().map(OrderDocuments::changed).orElse(""),
        line.service().course().map(Course::name).orElse(""),
        line.service().seat(),
        line.off()
            .map(off -> new PrintableItem.Off(off.words(line.quantity()), off.amount()))
            .or(() -> line.automatic().map(off -> new PrintableItem.Off(off.name(), off.amount())))
            .orElse(PrintableItem.Off.NONE));
  }

  private static String changed(OrderView.LineChange change) {
    return switch (change.kind()) {
      case ADDED -> "ADDED";
      case CHANGED ->
          change.quantityBefore() == null
              ? "NEW NOTE"
              : "WAS %dx".formatted(change.quantityBefore());
      case REMOVED -> "REMOVED";
    };
  }

  /**
   * The payments that the receipt lists: none for an order that one payment paid whole, whose way
   * to pay the receipt names already.
   */
  private static PrintableOrder.Payments payments(Optional<TillMoney> tillMoney) {
    return tillMoney
        .filter(TillMoney::isListed)
        .map(money ->
            new PrintableOrder.Payments(
                money.paid().stream().map(OrderDocuments::printable).toList(), amount(money.due())))
        .orElse(PrintableOrder.Payments.NONE);
  }

  private static PrintableOrder.Paid printable(TillMoney.Paid paid) {
    String way = paid.words();
    if (paid.tender().type() == OrderTender.Type.CARD_READER) {
      // A long brand would lose the card's digits in the receipt's narrow column.
      way = LONG_BRAND.matcher(way).replaceFirst("Card ");
    }
    return new PrintableOrder.Paid(
        way,
        amount(paid.amount()),
        paid.leftOnCard().map(OrderDocuments::amount),
        paid.tender().cardApplication().orElse(""));
  }

  private static BigDecimal amount(Money money) {
    return money.amount();
  }

  /** "Cash" for "cash at till"; an online payment says so only once the money arrived. */
  private static String paidWith(String method, OrderView.Payment payment) {
    if (method.equals("online")) {
      return payment == OrderView.Payment.AWAITING_CARD_PAYMENT ? "Online" : "Paid online";
    }
    if (method.equals("split")) {
      return "Several ways";
    }
    String words = method.replace(" at till", "");
    return words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
  }

  /** What the stamp tells staff: a partial refund still stamps the order as refunded. */
  private static PaymentState paymentState(OrderView.Payment payment) {
    return switch (payment) {
      case PAID -> PaymentState.PAID;
      case AWAITING_CARD_PAYMENT -> PaymentState.PENDING;
      case CASH_DUE -> PaymentState.COLLECT_CASH;
      case PARTIALLY_REFUNDED, REFUNDED -> PaymentState.REFUNDED;
    };
  }
}

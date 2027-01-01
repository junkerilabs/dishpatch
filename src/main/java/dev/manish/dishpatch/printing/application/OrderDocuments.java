package dev.manish.dishpatch.printing.application;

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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Turns an order, as the order module shows it, into the document that kitchen tickets and receipts
 * print (KAN-137). The templates use only the document, so they can be tested without orders or a
 * database.
 */
public final class OrderDocuments {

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
        order.label().orElse(""),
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
            amount(totals.refunded())),
        paymentState(order.payment()),
        paymentMethod.map(method -> paidWith(method, order.payment())).orElse(""),
        payments(tillMoney),
        order.specialInstructions(),
        order
            .lastChange()
            .map(change ->
                new PrintableOrder.Change(
                    change.at(), change.removed().stream().map(OrderDocuments::item).toList())));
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
        line.modifiers().stream()
            .map(modifier ->
                new PrintableItem.AddOn(
                    modifier.groupName(), modifier.choiceName(), modifier.priceDelta()))
            .toList(),
        line.specialInstructions(),
        line.change().map(OrderDocuments::changed).orElse(""));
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
        .filter(money -> money.paid().size() > 1 || money.due().amount().signum() > 0)
        .map(money ->
            new PrintableOrder.Payments(
                money.paid().stream()
                    .map(paid -> new PrintableOrder.Paid(paid.words(), amount(paid.amount())))
                    .toList(),
                amount(money.due())))
        .orElse(PrintableOrder.Payments.NONE);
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

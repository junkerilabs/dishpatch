package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.order.OrderView;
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
   * <p>A signed-in customer's name is not part of the order module's view, so such an order prints
   * without a name until a name is available to printing.
   *
   * @param order the order as stored when it was placed
   * @param zone the location's time zone, for every printed time
   * @param locale how the location writes numbers and money
   * @param due when the order should be ready, or {@link DueTime.Unknown}
   * @return the document
   */
  public static PrintableOrder from(OrderView order, ZoneId zone, Locale locale, DueTime due) {
    OrderView.Totals totals = order.totals();
    return new PrintableOrder(
        order.orderNumber(),
        order.isDelivery() ? Fulfillment.DELIVERY : Fulfillment.PICKUP,
        order.catering(),
        order.placedAt(),
        due,
        zone,
        locale,
        totals.total().currency(),
        customer(order),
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
        order.specialInstructions());
  }

  /** The guest's name and phone; a signed-in customer's are not in the order's view. */
  private static PrintableOrder.Customer customer(OrderView order) {
    return order
        .guest()
        .map(guest -> new PrintableOrder.Customer(guest.name(), guest.phone()))
        .orElseGet(() -> new PrintableOrder.Customer("", ""));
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

  private static PrintableItem item(OrderView.Line line) {
    return new PrintableItem(
        line.itemName(),
        line.quantity(),
        line.unitPrice(),
        line.modifiers().stream()
            .map(modifier -> new PrintableItem.AddOn(modifier.choiceName(), modifier.priceDelta()))
            .toList(),
        line.specialInstructions());
  }

  private static BigDecimal amount(Money money) {
    return money.amount();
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

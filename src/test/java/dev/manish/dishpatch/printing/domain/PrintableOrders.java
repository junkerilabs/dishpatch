package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.printing.domain.PrintableItem.AddOn;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Customer;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Delivery;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Totals;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.UnaryOperator;

/** Sample orders for the template tests, matching the legacy receipt tests where they overlap. */
final class PrintableOrders {

  static final PrintableStore STORE =
      new PrintableStore(
          "Makalu Pizza", List.of("123 Main St", "Allentown, PA 18101"), "+14847532984", "");

  static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  /** 01:27 UTC on Oct 14 is 9:27 PM on Oct 13 in New York. */
  static final Instant PLACED = Instant.parse("2026-10-14T01:27:00Z");

  private PrintableOrders() {}

  static BigDecimal usd(String amount) {
    return new BigDecimal(amount);
  }

  static Totals totals(String subtotal, String tax, String total) {
    return new Totals(
        usd(subtotal),
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        usd(tax),
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        usd(total),
        BigDecimal.ZERO);
  }

  static List<PrintableItem> items() {
    return List.of(
        new PrintableItem("Fried Calamari", 1, usd("12.95"), List.of(), ""),
        new PrintableItem(
            "Chicken Momo",
            2,
            usd("9.00"),
            List.of(
                new AddOn("Style", "Steamed", BigDecimal.ZERO),
                new AddOn("Extras", "Extra sauce", usd("0.50"))),
            "no cilantro"));
  }

  /** The delivery order from the legacy "modern receipt" tests. */
  static PrintableOrder delivery() {
    return new PrintableOrder(
        "ORDER-00002",
        Fulfillment.DELIVERY,
        "",
        false,
        "website",
        PLACED,
        DueTime.at(Instant.parse("2026-10-14T01:57:00Z")),
        NEW_YORK,
        Locale.US,
        Currency.getInstance("USD"),
        new Customer("James Doe", "+14847532984"),
        new Delivery(
            List.of("123 Oak Ave", "Apt 4", "Allentown, PA 18101"),
            Dropoff.LEAVE_AT_DOOR,
            "Gate code 1234"),
        items(),
        totals("30.95", "1.86", "32.81"),
        PaymentState.PAID,
        "Paid online",
        PrintableOrder.Payments.NONE,
        "Ring the side door",
        Optional.empty());
  }

  static PrintableOrder pickup() {
    return new PrintableOrder(
        "1042",
        Fulfillment.PICKUP,
        "",
        false,
        "website",
        PLACED,
        DueTime.inMinutes(20),
        NEW_YORK,
        Locale.US,
        Currency.getInstance("USD"),
        new Customer("Alex", "+17185550142"),
        Delivery.NONE,
        List.of(
            new PrintableItem("Margherita Pizza", 2, usd("9.50"), List.of(), ""),
            new PrintableItem(
                "Cola", 1, usd("2.00"), List.of(new AddOn("", "No ice", BigDecimal.ZERO)), "")),
        totals("21.00", "1.68", "22.68"),
        PaymentState.COLLECT_CASH,
        "Cash on pickup",
        PrintableOrder.Payments.NONE,
        "",
        Optional.empty());
  }

  static PrintableOrder refunded() {
    PrintableOrder order = delivery();
    return new PrintableOrder(
        order.orderNumber(),
        order.fulfillment(),
        order.label(),
        false,
        order.channel(),
        order.placedAt(),
        order.due(),
        order.zone(),
        order.locale(),
        order.currency(),
        order.customer(),
        order.delivery(),
        order.items(),
        new Totals(
            usd("30.95"),
            usd("3.99"),
            usd("1.50"),
            usd("1.00"),
            usd("0.35"),
            usd("1.86"),
            usd("5.00"),
            usd("4.00"),
            usd("38.65"),
            usd("12.95")),
        PaymentState.REFUNDED,
        "Paid online",
        PrintableOrder.Payments.NONE,
        order.notes(),
        Optional.empty());
  }

  /** Guests at a table, who get their food course by course (KAN-485, KAN-486). */
  static PrintableOrder table() {
    PrintableOrder order = pickup();
    return new PrintableOrder(
        order.orderNumber(),
        Fulfillment.FOR_HERE,
        "Table 6",
        false,
        "till",
        order.placedAt(),
        DueTime.UNKNOWN,
        order.zone(),
        order.locale(),
        order.currency(),
        new Customer("", ""),
        Delivery.NONE,
        List.of(
            dish("Mango lassi", "5.00", "Drinks", Optional.of(2)),
            dish("Jhol momo", "12.50", "Starters", Optional.of(1)),
            dish("Momo platter (20)", "21.00", "Starters", Optional.empty())),
        order.totals(),
        PaymentState.COLLECT_CASH,
        "",
        PrintableOrder.Payments.NONE,
        "Allergy: peanuts, seat 3",
        Optional.empty(),
        Optional.of(4),
        Optional.empty(),
        "4 mains");
  }

  private static PrintableItem dish(
      String name, String price, String course, Optional<Integer> seat) {
    return new PrintableItem(
        name, 1, usd(price), List.of(), "", "", course, seat, PrintableItem.Off.NONE);
  }

  /** A long order: many items, long names, notes and a due time on another day. */
  static PrintableOrder longOrder() {
    PrintableOrder order = pickup();
    return new PrintableOrder(
        "ONLINE-2026-1234567890",
        Fulfillment.PICKUP,
        "",
        false,
        "till",
        PLACED,
        DueTime.at(Instant.parse("2026-10-15T16:00:00Z")),
        NEW_YORK,
        Locale.US,
        order.currency(),
        new Customer("María José García López", ""),
        Delivery.NONE,
        List.of(
            new PrintableItem(
                "Himalayan Chicken Tikka Masala Family Platter With Naan",
                1,
                usd("24.00"),
                List.of(
                    new AddOn("Extras", "Extra garlic naan", usd("3.00")),
                    new AddOn(
                        "Spice level",
                        "very hot, please make it as hot as you can",
                        BigDecimal.ZERO)),
                "Pack the sauces separately so the naan stays crisp on the way home"),
            new PrintableItem("Crème brûlée", 3, usd("6.50"), List.of(), ""),
            new PrintableItem("Mango lassi", 12, usd("4.25"), List.of(), "")),
        totals("94.50", "7.56", "102.06"),
        PaymentState.PENDING,
        "Online",
        PrintableOrder.Payments.NONE,
        "Birthday order: please add 12 sets of cutlery and write 'Happy 40th Ana' on the box",
        Optional.empty());
  }

  static PrintableOrder with(PrintableOrder order, UnaryOperator<Builder> change) {
    return change.apply(new Builder(order)).build();
  }

  /** Copies a sample order with a few parts changed. */
  static final class Builder {
    private final PrintableOrder base;
    private List<PrintableItem> items;
    private PaymentState payment;
    private DueTime due;
    private Delivery delivery;
    private Customer customer;
    private boolean catering;
    private Fulfillment fulfillment;
    private String label;
    private PrintableOrder.Payments payments;
    private Optional<PrintableOrder.Change> change = Optional.empty();

    Builder(PrintableOrder base) {
      this.base = base;
      this.items = base.items();
      this.payment = base.paymentState();
      this.due = base.due();
      this.delivery = base.delivery();
      this.customer = base.customer();
      this.catering = base.catering();
      this.fulfillment = base.fulfillment();
      this.label = base.label();
      this.payments = base.payments();
    }

    Builder payments(PrintableOrder.Payments value) {
      payments = value;
      return this;
    }

    Builder items(List<PrintableItem> value) {
      items = value;
      return this;
    }

    Builder payment(PaymentState value) {
      payment = value;
      return this;
    }

    Builder due(DueTime value) {
      due = value;
      return this;
    }

    Builder delivery(Delivery value) {
      delivery = value;
      return this;
    }

    Builder customer(Customer value) {
      customer = value;
      return this;
    }

    Builder catering() {
      catering = true;
      return this;
    }

    Builder change(PrintableOrder.Change value) {
      change = Optional.of(value);
      return this;
    }

    Builder forHere(String value) {
      fulfillment = Fulfillment.FOR_HERE;
      label = value;
      return this;
    }

    PrintableOrder build() {
      return new PrintableOrder(
          base.orderNumber(),
          fulfillment,
          label,
          catering,
          base.channel(),
          base.placedAt(),
          due,
          base.zone(),
          base.locale(),
          base.currency(),
          customer,
          delivery,
          items,
          base.totals(),
          payment,
          base.paidWith(),
          payments,
          base.notes(),
          change);
    }
  }
}

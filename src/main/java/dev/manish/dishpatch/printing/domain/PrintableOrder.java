package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Everything a ticket or receipt prints about one order, taken from the order snapshot. Templates
 * read only this model, so printing is tested without a database. Empty text and empty lists mean
 * "not given"; amounts that do not apply are zero.
 *
 * @param orderNumber the order number customers and staff see
 * @param fulfillment pickup, delivery or for here
 * @param label what staff call the order by, such as a table number, or empty
 * @param catering whether it is a catering order, which both printouts say on top
 * @param channel where the order was placed, such as {@code website}
 * @param placedAt when the order was placed
 * @param due when the order should be ready
 * @param zone the location's time zone, for every printed time
 * @param locale how numbers and money are written
 * @param currency the order's currency
 * @param customer who ordered
 * @param delivery where and how a delivery goes; {@link Delivery#NONE} for any other order
 * @param items what was ordered
 * @param totals the order's money totals
 * @param paymentState what the payment stamp says
 * @param paidWith how it is paid, such as "Cash" or "Paid online", or empty
 * @param payments the payments to list, when several pay the order or a part is still due
 * @param notes the customer's note for the whole order, or empty
 * @param change what staff changed last, which the kitchen reads; empty for nothing
 * @param guests how many guests eat, or empty when nobody said (KAN-485)
 * @param sentCourse the course this is about, when staff just sent it, or empty for the whole order
 *     (KAN-486)
 * @param toCome what staff send to the kitchen later, such as "4 mains", or empty (KAN-486)
 */
public record PrintableOrder(
    String orderNumber,
    Fulfillment fulfillment,
    String label,
    boolean catering,
    String channel,
    Instant placedAt,
    DueTime due,
    ZoneId zone,
    Locale locale,
    Currency currency,
    Customer customer,
    Delivery delivery,
    List<PrintableItem> items,
    Totals totals,
    PaymentState paymentState,
    String paidWith,
    Payments payments,
    String notes,
    Optional<Change> change,
    Optional<Integer> guests,
    Optional<String> sentCourse,
    String toCome) {

  /** Requires every part; copies the items. */
  public PrintableOrder {
    requireNonNull(orderNumber, "orderNumber");
    requireNonNull(fulfillment, "fulfillment");
    requireNonNull(label, "label");
    requireNonNull(channel, "channel");
    requireNonNull(placedAt, "placedAt");
    requireNonNull(due, "due");
    requireNonNull(zone, "zone");
    requireNonNull(locale, "locale");
    requireNonNull(currency, "currency");
    requireNonNull(customer, "customer");
    requireNonNull(delivery, "delivery");
    items = List.copyOf(items);
    requireNonNull(totals, "totals");
    requireNonNull(paymentState, "paymentState");
    requireNonNull(paidWith, "paidWith");
    requireNonNull(payments, "payments");
    requireNonNull(notes, "notes");
    requireNonNull(change, "change");
    requireNonNull(guests, "guests");
    requireNonNull(sentCourse, "sentCourse");
    requireNonNull(toCome, "toCome");
  }

  /**
   * A whole order whose guests nobody counted.
   *
   * @param orderNumber as above
   * @param fulfillment as above
   * @param label as above
   * @param catering as above
   * @param channel as above
   * @param placedAt as above
   * @param due as above
   * @param zone as above
   * @param locale as above
   * @param currency as above
   * @param customer as above
   * @param delivery as above
   * @param items as above
   * @param totals as above
   * @param paymentState as above
   * @param paidWith as above
   * @param notes as above
   * @param change as above
   */
  public PrintableOrder(
      String orderNumber,
      Fulfillment fulfillment,
      String label,
      boolean catering,
      String channel,
      Instant placedAt,
      DueTime due,
      ZoneId zone,
      Locale locale,
      Currency currency,
      Customer customer,
      Delivery delivery,
      List<PrintableItem> items,
      Totals totals,
      PaymentState paymentState,
      String paidWith,
      String notes,
      Optional<Change> change) {
    this(
        orderNumber,
        fulfillment,
        label,
        catering,
        channel,
        placedAt,
        due,
        zone,
        locale,
        currency,
        customer,
        delivery,
        items,
        totals,
        paymentState,
        paidWith,
        Payments.NONE,
        notes,
        change,
        Optional.empty(),
        Optional.empty(),
        "");
  }

  /**
   * A whole order whose guests nobody counted.
   *
   * @param orderNumber as above
   * @param fulfillment as above
   * @param label as above
   * @param catering as above
   * @param channel as above
   * @param placedAt as above
   * @param due as above
   * @param zone as above
   * @param locale as above
   * @param currency as above
   * @param customer as above
   * @param delivery as above
   * @param items as above
   * @param totals as above
   * @param paymentState as above
   * @param paidWith as above
   * @param payments as above
   * @param notes as above
   * @param change as above
   */
  public PrintableOrder(
      String orderNumber,
      Fulfillment fulfillment,
      String label,
      boolean catering,
      String channel,
      Instant placedAt,
      DueTime due,
      ZoneId zone,
      Locale locale,
      Currency currency,
      Customer customer,
      Delivery delivery,
      List<PrintableItem> items,
      Totals totals,
      PaymentState paymentState,
      String paidWith,
      Payments payments,
      String notes,
      Optional<Change> change) {
    this(
        orderNumber,
        fulfillment,
        label,
        catering,
        channel,
        placedAt,
        due,
        zone,
        locale,
        currency,
        customer,
        delivery,
        items,
        totals,
        paymentState,
        paidWith,
        payments,
        notes,
        change,
        Optional.empty(),
        Optional.empty(),
        "");
  }

  /**
   * The same order, as the ticket of one course that staff just sent.
   *
   * @param course the course's name
   * @return the order
   */
  public PrintableOrder ofCourse(String course) {
    return new PrintableOrder(
        orderNumber,
        fulfillment,
        label,
        catering,
        channel,
        placedAt,
        due,
        zone,
        locale,
        currency,
        customer,
        delivery,
        items,
        totals,
        paymentState,
        paidWith,
        payments,
        notes,
        change,
        guests,
        Optional.of(course),
        toCome);
  }

  /**
   * The same order, which has more for the kitchen later.
   *
   * @param later what waits, such as "4 mains", or empty
   * @return the order
   */
  public PrintableOrder withToCome(String later) {
    return new PrintableOrder(
        orderNumber,
        fulfillment,
        label,
        catering,
        channel,
        placedAt,
        due,
        zone,
        locale,
        currency,
        customer,
        delivery,
        items,
        totals,
        paymentState,
        paidWith,
        payments,
        notes,
        change,
        guests,
        sentCourse,
        later);
  }

  /** Whether its dishes are for guests by their places, so that one without is for all. */
  boolean isBySeat() {
    return items.stream().anyMatch(item -> item.seat().isPresent());
  }

  /**
   * The receipt of one guest, where several paid the order.
   *
   * @param dishes what the guest paid for; empty for a part of everything
   * @param share what those come to, or the order's totals
   * @param state whether the payment still holds
   * @param paid the guest's payment
   * @return the document
   */
  public PrintableOrder forGuest(
      List<PrintableItem> dishes, Totals share, PaymentState state, Paid paid) {
    boolean ofEverything = dishes.isEmpty();
    return new PrintableOrder(
        orderNumber,
        fulfillment,
        label,
        catering,
        channel,
        placedAt,
        due,
        zone,
        locale,
        currency,
        customer,
        delivery,
        ofEverything ? items : dishes,
        share,
        state,
        paid.way(),
        ofEverything || paid.leftOnCard().isPresent() || !paid.application().isEmpty()
            ? new Payments(List.of(paid), BigDecimal.ZERO)
            : Payments.NONE,
        notes,
        change,
        guests,
        sentCourse,
        toCome);
  }

  /**
   * The payments that a receipt lists.
   *
   * @param paid each payment, oldest first
   * @param due what is still to be paid; zero for nothing
   */
  public record Payments(List<Paid> paid, BigDecimal due) {

    /** Nothing to list: one payment pays the order, or none does yet. */
    public static final Payments NONE = new Payments(List.of(), BigDecimal.ZERO);

    /** Copies the payments. */
    public Payments {
      paid = List.copyOf(paid);
      requireNonNull(due, "due");
    }
  }

  /**
   * One payment.
   *
   * @param way what it was made with, such as "Cash" or "Card 4242"
   * @param amount what it pays of the order, with the tip
   * @param leftOnCard what it left on the guest's gift card; empty for any other way
   * @param application the application on the card's chip, for a card held to a reader; empty for
   *     none
   */
  public record Paid(
      String way, BigDecimal amount, Optional<BigDecimal> leftOnCard, String application) {

    /** Requires every part. */
    public Paid {
      requireNonNull(way, "way");
      requireNonNull(amount, "amount");
      requireNonNull(leftOnCard, "leftOnCard");
      requireNonNull(application, "application");
    }

    /**
     * A payment with neither a gift card nor a reader.
     *
     * @param way what it was made with
     * @param amount what it pays
     */
    public Paid(String way, BigDecimal amount) {
      this(way, amount, Optional.empty(), "");
    }
  }

  /**
   * The last time staff changed the order.
   *
   * @param at when
   * @param removed what they took off
   */
  public record Change(Instant at, List<PrintableItem> removed) {

    /** Requires the time; copies the items. */
    public Change {
      requireNonNull(at, "at");
      removed = List.copyOf(removed);
    }
  }

  /**
   * The due time as both printouts show it: "READY BY 9:57 PM", with the date when it is not the
   * day the order was placed, or "READY IN ~20 MIN" for an estimate.
   *
   * @return the text, or empty when the due time is unknown
   */
  public Optional<String> dueText() {
    String label = fulfillment == Fulfillment.DELIVERY ? "DELIVER BY" : "READY BY";
    return switch (due) {
      case DueTime.At at -> {
        String time = ReceiptFormats.time(at.time(), zone);
        String day = ReceiptFormats.date(at.time(), zone);
        boolean sameDay = day.equals(ReceiptFormats.date(placedAt, zone));
        yield Optional.of("%s %s".formatted(label, sameDay ? time : day + ", " + time));
      }
      case DueTime.InMinutes estimate ->
          Optional.of("READY IN ~%d MIN".formatted(estimate.minutes()));
      case DueTime.Unknown unknown -> Optional.empty();
    };
  }

  /**
   * The kind of order with its label, as both printouts show it: "FOR HERE" or "FOR HERE - TABLE
   * 12".
   *
   * @return the text
   */
  public String fulfillmentText() {
    return label.isBlank()
        ? fulfillment.printed()
        : fulfillment.printed() + " - " + CustomerReceipt.upper(label);
  }

  /** Total quantity across the items. */
  public int itemCount() {
    return items.stream().mapToInt(PrintableItem::quantity).sum();
  }

  /**
   * Who ordered.
   *
   * @param name the customer's name, or empty for an anonymous order
   * @param phone the customer's phone in E.164 form, or empty
   */
  public record Customer(String name, String phone) {

    /** Requires both parts. */
    public Customer {
      requireNonNull(name, "name");
      requireNonNull(phone, "phone");
    }
  }

  /**
   * Where and how a delivery goes.
   *
   * @param addressLines the delivery address, one entry per line
   * @param dropoff how the driver hands it over
   * @param driverNote the customer's note for the driver, or empty
   */
  public record Delivery(List<String> addressLines, Dropoff dropoff, String driverNote) {

    /** No delivery: a pickup order. */
    public static final Delivery NONE = new Delivery(List.of(), Dropoff.UNSPECIFIED, "");

    /** Requires every part; copies the address. */
    public Delivery {
      addressLines = List.copyOf(addressLines);
      requireNonNull(dropoff, "dropoff");
      requireNonNull(driverNote, "driverNote");
    }
  }

  /**
   * The order's money, as the order snapshot holds it. Printing never recomputes these.
   *
   * @param subtotal items before fees, tax and discounts
   * @param deliveryFee the delivery fee, or zero
   * @param restaurantFee the location's own fee, or zero
   * @param serviceFee the Dishpatch service fee the customer paid, or zero
   * @param creditCardSurcharge the credit card surcharge the customer paid, or zero
   * @param tax the tax, or zero
   * @param discount the discount as a positive amount, or zero
   * @param tip the tip, or zero
   * @param total what the customer pays
   * @param refunded what was refunded, or zero
   * @param serviceCharge the service charge for the table, or zero
   * @param taxExempt the buyer who pays no tax, with the number of their certificate, or empty
   * @param rewards the coupon and the points that are part of the discount, in words
   */
  public record Totals(
      BigDecimal subtotal,
      BigDecimal deliveryFee,
      BigDecimal restaurantFee,
      BigDecimal serviceFee,
      BigDecimal creditCardSurcharge,
      BigDecimal tax,
      BigDecimal discount,
      BigDecimal tip,
      BigDecimal total,
      BigDecimal refunded,
      BigDecimal serviceCharge,
      String taxExempt,
      List<String> rewards) {

    /** Requires every amount. */
    public Totals {
      requireNonNull(subtotal, "subtotal");
      requireNonNull(deliveryFee, "deliveryFee");
      requireNonNull(restaurantFee, "restaurantFee");
      requireNonNull(serviceFee, "serviceFee");
      requireNonNull(creditCardSurcharge, "creditCardSurcharge");
      requireNonNull(tax, "tax");
      requireNonNull(discount, "discount");
      requireNonNull(tip, "tip");
      requireNonNull(total, "total");
      requireNonNull(refunded, "refunded");
      requireNonNull(taxExempt, "taxExempt");
      requireNonNull(serviceCharge, "serviceCharge");
      rewards = List.copyOf(rewards);
    }

    /**
     * An order without a service charge that is taxed.
     *
     * @param subtotal as above
     * @param deliveryFee as above
     * @param restaurantFee as above
     * @param serviceFee as above
     * @param creditCardSurcharge as above
     * @param tax as above
     * @param discount as above
     * @param tip as above
     * @param total as above
     * @param refunded as above
     */
    @SuppressWarnings("java:S107") // The parts of a total.
    public Totals(
        BigDecimal subtotal,
        BigDecimal deliveryFee,
        BigDecimal restaurantFee,
        BigDecimal serviceFee,
        BigDecimal creditCardSurcharge,
        BigDecimal tax,
        BigDecimal discount,
        BigDecimal tip,
        BigDecimal total,
        BigDecimal refunded) {
      this(
          subtotal,
          deliveryFee,
          restaurantFee,
          serviceFee,
          creditCardSurcharge,
          tax,
          discount,
          tip,
          total,
          refunded,
          BigDecimal.ZERO.setScale(total.scale()),
          "",
          List.of());
    }
  }
}

package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;

/**
 * Everything a ticket or receipt prints about one order, taken from the order snapshot. Templates
 * read only this model, so printing is tested without a database. Empty text and empty lists mean
 * "not given"; amounts that do not apply are zero.
 *
 * @param orderNumber the order number customers and staff see
 * @param fulfillment pickup or delivery
 * @param placedAt when the order was placed
 * @param due when the order should be ready
 * @param zone the location's time zone, for every printed time
 * @param locale how numbers and money are written
 * @param currency the order's currency
 * @param customer who ordered
 * @param delivery where and how a delivery goes; {@link Delivery#NONE} for pickup
 * @param items what was ordered
 * @param totals the order's money totals
 * @param paymentState what the payment stamp says
 * @param notes the customer's note for the whole order, or empty
 */
public record PrintableOrder(
    String orderNumber,
    Fulfillment fulfillment,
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
    String notes) {

  /** Requires every part; copies the items. */
  public PrintableOrder {
    requireNonNull(orderNumber, "orderNumber");
    requireNonNull(fulfillment, "fulfillment");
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
    requireNonNull(notes, "notes");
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
   * @param serviceFee the service fee, or zero
   * @param tax the tax, or zero
   * @param discount the discount as a positive amount, or zero
   * @param tip the tip, or zero
   * @param total what the customer pays
   * @param refunded what was refunded, or zero
   */
  public record Totals(
      BigDecimal subtotal,
      BigDecimal deliveryFee,
      BigDecimal serviceFee,
      BigDecimal tax,
      BigDecimal discount,
      BigDecimal tip,
      BigDecimal total,
      BigDecimal refunded) {

    /** Requires every amount. */
    public Totals {
      requireNonNull(subtotal, "subtotal");
      requireNonNull(deliveryFee, "deliveryFee");
      requireNonNull(serviceFee, "serviceFee");
      requireNonNull(tax, "tax");
      requireNonNull(discount, "discount");
      requireNonNull(tip, "tip");
      requireNonNull(total, "total");
      requireNonNull(refunded, "refunded");
    }
  }
}

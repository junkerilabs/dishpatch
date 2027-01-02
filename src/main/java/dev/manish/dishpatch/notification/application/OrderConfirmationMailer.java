package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.application.OrderRecipients.Recipient;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.TillMoney;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Builds and sends an order's confirmation email when its task runs (KAN-105), from the order as it
 * was written, never from today's menu. Amounts are shown in the order's currency and the time in
 * the location's time zone. A guest's email links to their order; a signed-in customer reads it in
 * their account.
 */
@Service
public class OrderConfirmationMailer {

  private static final Logger LOG = LoggerFactory.getLogger(OrderConfirmationMailer.class);
  private static final ZoneId UTC = ZoneId.of("UTC");
  private static final String TEMPLATE = "order-confirmation";

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final OrderRecipients recipients;
  private final OrderEmailSettings settings;
  private final Mailer mailer;
  private final TransactionTemplate transactions;

  /**
   * Creates the mailer.
   *
   * @param orders reads the order
   * @param locations reads the location's name and time zone
   * @param recipients finds who to write to
   * @param settings the location's reply-to address
   * @param mailer renders and sends the email
   * @param transactions reads the order and issues a guest's link before the email is sent
   */
  OrderConfirmationMailer(
      OrderLookup orders,
      LocationProfiles locations,
      OrderRecipients recipients,
      OrderEmailSettings settings,
      Mailer mailer,
      TransactionTemplate transactions) {
    this.orders = orders;
    this.locations = locations;
    this.recipients = recipients;
    this.settings = settings;
    this.mailer = mailer;
    this.transactions = transactions;
  }

  /**
   * Sends the confirmation of an order in the bound tenant. Nothing is sent for an order that is
   * gone, a card payment that has not arrived, a location that sends no order emails, or a customer
   * whose account is turned off.
   *
   * @param orderId the order
   */
  public void send(UUID orderId) {
    sendUnlessHeldBack(orderId, false);
  }

  /**
   * Sends an order's confirmation again because staff asked for it, also where the location sends
   * no order emails by itself. Otherwise as {@link #send(UUID)}.
   *
   * @param orderId the order
   */
  public void sendReceipt(UUID orderId) {
    sendUnlessHeldBack(orderId, true);
  }

  /**
   * Sends an order's receipt to an address that is used for this one email (KAN-493). It carries no
   * link to the order, which is for the guest who placed it.
   *
   * @param orderId the order
   * @param email where it goes
   * @throws org.springframework.mail.MailException when the mail server does not take it
   */
  public void sendReceiptTo(UUID orderId, String email) {
    transactions
        .execute(status ->
            orders
                .find(orderId)
                .map(order -> {
                  Map<String, Object> variables = variables(order);
                  variables.put("name", "");
                  variables.put("link", "");
                  variables.put("receipt", true);
                  return MailMessage.toGuest(
                      email,
                      "Your receipt for order %s".formatted(order.orderNumber()),
                      TEMPLATE,
                      variables,
                      settings.forLocation(order.locationId()).replyTo().orElse(null));
                }))
        .ifPresent(mailer::send);
  }

  private void sendUnlessHeldBack(UUID orderId, boolean askedFor) {
    // The email goes out after the transaction commits, so a slow mail server holds no connection.
    // TransactionTemplate.execute is declared nullable; prepare never returns null.
    Objects.requireNonNullElse(
            transactions.execute(status -> prepare(orderId, askedFor)),
            Optional.<MailMessage>empty())
        .ifPresent(mailer::send);
  }

  private Optional<MailMessage> prepare(UUID orderId, boolean askedFor) {
    Optional<OrderView> found = orders.find(orderId);
    if (found.isEmpty()) {
      LOG.atWarn()
          .setMessage("No confirmation sent: the order is gone")
          .addKeyValue("orderId", orderId)
          .log();
      return Optional.empty();
    }
    OrderView order = found.get();
    if (order.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT) {
      // Confirmed when the card payment arrives, so a failed payment never reads as an order.
      return Optional.empty();
    }
    Optional<LocationProfile> location = locations.find(order.locationId());
    if (!askedFor && !location.map(LocationProfile::sendsOrderEmails).orElse(true)) {
      return Optional.empty();
    }
    Optional<Recipient> recipient = recipients.of(order);
    if (recipient.isEmpty()) {
      LOG.atInfo()
          .setMessage("No confirmation sent: the customer cannot be reached")
          .addKeyValue("orderId", orderId)
          .log();
      return Optional.empty();
    }
    Map<String, Object> variables = variables(order);
    variables.put("name", recipient.get().name());
    variables.put("link", recipient.get().link().orElse(""));
    variables.put("receipt", false);
    return Optional.of(
        MailMessage.toGuest(
            recipient.get().email(),
            "Your order %s is placed".formatted(order.orderNumber()),
            TEMPLATE,
            variables,
            settings.forLocation(order.locationId()).replyTo().orElse(null)));
  }

  /** What the email says about the order, whoever it goes to. */
  private Map<String, Object> variables(OrderView order) {
    Optional<LocationProfile> location = locations.find(order.locationId());
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("orderNumber", order.orderNumber());
    variables.put("locationName", location.map(LocationProfile::name).orElse(""));
    variables.put("delivery", order.isDelivery());
    variables.put("forHere", order.isForHere());
    variables.put("paid", order.payment() == OrderView.Payment.PAID);
    variables.put("placedAt", placedAt(order, location));
    variables.put("requestedTime", requestedTime(order, location));
    variables.put("catering", order.catering());
    variables.put("lines", lines(order));
    variables.put("totals", totals(order.totals(), orders.tillMoney(order.id())));
    return variables;
  }

  /**
   * When an order was placed, in its location's time zone, as every order email shows it.
   *
   * @param order the order
   * @param location its location, if it still exists
   * @return the time, such as "Saturday, December 19 at 12:00 PM EST"
   */
  static String placedAt(OrderView order, Optional<LocationProfile> location) {
    return localTime(order.placedAt(), location);
  }

  /**
   * The later time the customer asked for (KAN-298), in the location's time zone.
   *
   * @param order the order
   * @param location its location, if it still exists
   * @return the time, or empty text for an order for as soon as possible
   */
  static String requestedTime(OrderView order, Optional<LocationProfile> location) {
    return order.requestedTime().map(time -> localTime(time, location)).orElse("");
  }

  private static String localTime(Instant time, Optional<LocationProfile> location) {
    return EmailTimes.format(time, location.map(LocationProfile::timeZone).orElse(UTC));
  }

  private static List<Map<String, Object>> lines(OrderView order) {
    Currency currency = order.totals().total().currency();
    List<Map<String, Object>> lines = new ArrayList<>();
    for (OrderView.Line line : order.lines()) {
      Map<String, Object> shown = new LinkedHashMap<>();
      shown.put("quantity", line.quantity());
      shown.put("name", line.itemName());
      shown.put(
          "choices",
          line.counted().stream()
              .map(modifier -> "%s: %s".formatted(modifier.groupName(), modifier.choiceName()))
              .toList());
      // A guest's own words never go to an address nobody confirmed (KAN-329).
      shown.put("note", order.guest().isPresent() ? "" : line.specialInstructions());
      shown.put("total", EmailMoney.format(line.lineTotal(), currency));
      shown.put(
          "off",
          line.off()
              .map(off ->
                  "%s: %s"
                      .formatted(
                          off.words(line.quantity()),
                          EmailMoney.format(off.amount().negate(), currency)))
              .or(() ->
                  line.automatic()
                      .map(off ->
                          "%s: %s"
                              .formatted(
                                  off.name(), EmailMoney.format(off.amount().negate(), currency))))
              .orElse(""));
      lines.add(shown);
    }
    return lines;
  }

  private static List<Map<String, String>> totals(
      OrderView.Totals totals, Optional<TillMoney> tillMoney) {
    List<Map<String, String>> rows = new ArrayList<>();
    row(rows, "Subtotal", totals.subtotal(), true);
    if (totals.discount().amount().signum() != 0) {
      rows.add(
          Map.of(
              "label",
              "Discount",
              "amount",
              EmailMoney.format(
                  totals.discount().amount().negate(), totals.discount().currency())));
    }
    row(
        rows,
        totals
            .taxExemption()
            .map(exempt -> "Tax exempt (%s, No. %s)".formatted(exempt.name(), exempt.number()))
            .orElse("Tax"),
        totals.tax(),
        true);
    // The restaurant's own fee and the Dishpatch service fee are separate lines (KAN-227), and a
    // credit card surcharge is its own line too (KAN-238).
    row(rows, "Restaurant fee", totals.restaurantFee(), false);
    row(rows, "Service charge", totals.serviceCharge(), false);
    row(rows, "Service fee", totals.serviceFee(), false);
    row(rows, "Credit card surcharge", totals.creditCardSurcharge(), false);
    row(rows, "Delivery fee", totals.deliveryFee(), false);
    row(rows, "Tip", totals.tip(), false);
    row(rows, "Total", totals.total(), true);
    tillMoney
        .filter(TillMoney::isListed)
        .ifPresent(money -> {
          for (TillMoney.Paid paid : money.paid()) {
            row(rows, "Paid: " + named(paid), paid.amount(), true);
            paid.leftOnCard().ifPresent(left -> row(rows, "Left on the gift card", left, true));
          }
          row(rows, "Left to pay", money.due(), false);
        });
    return rows;
  }

  /** What a payment was made with, and the chip's application, which a card's receipt names. */
  private static String named(TillMoney.Paid paid) {
    return paid.tender()
        .cardApplication()
        .map(application -> "%s, %s".formatted(paid.words(), application))
        .orElseGet(paid::words);
  }

  private static void row(
      List<Map<String, String>> rows, String label, Money amount, boolean always) {
    if (always || amount.amount().signum() != 0) {
      rows.add(
          Map.of("label", label, "amount", EmailMoney.format(amount.amount(), amount.currency())));
    }
  }
}

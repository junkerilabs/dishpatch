package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Builds and sends an order's confirmation email when its task runs (KAN-105), from the order as it
 * was written, never from today's menu. Amounts are shown in the order's currency and the time in
 * the location's time zone. A guest's email links to their order; a signed-in customer reads it in
 * their account.
 */
@Service
public class OrderConfirmationMailer {

  private static final Logger LOG = LoggerFactory.getLogger(OrderConfirmationMailer.class);
  private static final Locale LOCALE = Locale.US;
  private static final ZoneId UTC = ZoneId.of("UTC");
  private static final DateTimeFormatter PLACED_AT =
      DateTimeFormatter.ofPattern("EEEE, MMMM d 'at' h:mm a z", LOCALE);

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final CustomerContacts customers;
  private final GuestOrderLinks guestLinks;
  private final OrderEmailProperties properties;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param orders reads the order
   * @param locations reads the location's name and time zone
   * @param customers reads a signed-in customer's address
   * @param guestLinks issues a guest's link to their order
   * @param properties the guest order page
   * @param mailer renders and sends the email
   */
  public OrderConfirmationMailer(
      OrderLookup orders,
      LocationProfiles locations,
      CustomerContacts customers,
      GuestOrderLinks guestLinks,
      OrderEmailProperties properties,
      Mailer mailer) {
    this.orders = orders;
    this.locations = locations;
    this.customers = customers;
    this.guestLinks = guestLinks;
    this.properties = properties;
    this.mailer = mailer;
  }

  /**
   * Sends the confirmation of an order in the bound tenant. Nothing is sent for an order that is
   * gone, a card payment that has not arrived, or a customer whose account is turned off.
   *
   * @param orderId the order
   */
  @Transactional
  public void send(UUID orderId) {
    Optional<OrderView> found = orders.find(orderId);
    if (found.isEmpty()) {
      LOG.atWarn()
          .setMessage("No confirmation sent: the order is gone")
          .addKeyValue("orderId", orderId)
          .log();
      return;
    }
    OrderView order = found.get();
    if (order.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT) {
      // Confirmed when the card payment arrives, so a failed payment never reads as an order.
      return;
    }
    Optional<Recipient> recipient = recipient(order);
    if (recipient.isEmpty()) {
      LOG.atInfo()
          .setMessage("No confirmation sent: the customer cannot be reached")
          .addKeyValue("orderId", orderId)
          .log();
      return;
    }
    Optional<LocationProfile> location = locations.find(order.locationId());
    ZoneId zone = location.map(LocationProfile::timeZone).orElse(UTC);
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("name", recipient.get().name());
    variables.put("orderNumber", order.orderNumber());
    variables.put("locationName", location.map(LocationProfile::name).orElse(""));
    variables.put("delivery", order.deliveryAddress().isPresent());
    variables.put("placedAt", PLACED_AT.format(order.placedAt().atZone(zone)));
    variables.put("lines", lines(order));
    variables.put("totals", totals(order.totals()));
    variables.put("link", recipient.get().link().orElse(""));
    mailer.send(
        new MailMessage(
            recipient.get().email(),
            "Your order %s is placed".formatted(order.orderNumber()),
            "order-confirmation",
            variables));
  }

  private Optional<Recipient> recipient(OrderView order) {
    if (order.guest().isPresent()) {
      OrderView.Guest guest = order.guest().get();
      String link =
          UriComponentsBuilder.fromUri(properties.guestOrderUrl())
              .queryParam("token", guestLinks.issueLink(order.id()))
              .build()
              .toUriString();
      return Optional.of(new Recipient(guest.email(), guest.name(), Optional.of(link)));
    }
    return order
        .customerId()
        .flatMap(customers::find)
        .map(contact -> new Recipient(contact.email(), contact.name(), Optional.empty()));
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
          line.modifiers().stream()
              .map(modifier -> "%s: %s".formatted(modifier.groupName(), modifier.choiceName()))
              .toList());
      shown.put("note", line.specialInstructions());
      shown.put("total", money(line.lineTotal(), currency));
      lines.add(shown);
    }
    return lines;
  }

  private static List<Map<String, String>> totals(OrderView.Totals totals) {
    List<Map<String, String>> rows = new ArrayList<>();
    row(rows, "Subtotal", totals.subtotal(), true);
    if (totals.discount().amount().signum() != 0) {
      rows.add(
          Map.of(
              "label",
              "Discount",
              "amount",
              money(totals.discount().amount().negate(), totals.discount().currency())));
    }
    row(rows, "Tax", totals.tax(), true);
    row(rows, "Service fee", totals.serviceFee(), false);
    row(rows, "Delivery fee", totals.deliveryFee(), false);
    row(rows, "Tip", totals.tip(), false);
    row(rows, "Total", totals.total(), true);
    return rows;
  }

  private static void row(
      List<Map<String, String>> rows, String label, Money amount, boolean always) {
    if (always || amount.amount().signum() != 0) {
      rows.add(Map.of("label", label, "amount", money(amount.amount(), amount.currency())));
    }
  }

  private static String money(BigDecimal amount, Currency currency) {
    NumberFormat format = NumberFormat.getCurrencyInstance(LOCALE);
    format.setCurrency(currency);
    format.setMinimumFractionDigits(currency.getDefaultFractionDigits());
    format.setMaximumFractionDigits(currency.getDefaultFractionDigits());
    return format.format(amount);
  }

  /**
   * Who the confirmation goes to.
   *
   * @param email their address
   * @param name their name
   * @param link a guest's link to the order, empty for a signed-in customer
   */
  private record Recipient(String email, String name, Optional<String> link) {}
}

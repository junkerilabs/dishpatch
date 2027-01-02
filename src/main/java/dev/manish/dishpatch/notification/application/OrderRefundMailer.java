package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.application.OrderRecipients.Recipient;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.RefundNotices;
import dev.manish.dishpatch.payment.RefundNotices.RefundNotice;
import dev.manish.dishpatch.payment.RefundNotices.Way;
import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Emails a guest what was refunded and where the money went. Like a cancellation it is about their
 * money, so a signed-in customer who turned order updates off still gets it, and only a location
 * that turned its order emails off sends none.
 */
@Service
public class OrderRefundMailer {

  private final RefundNotices refunds;
  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final OrderRecipients recipients;
  private final OrderEmailSettings settings;
  private final OrderStatusMailer updates;
  private final Mailer mailer;
  private final TransactionTemplate transactions;

  /**
   * Creates the mailer.
   *
   * @param refunds reads the refund
   * @param orders reads the order
   * @param locations reads the location's name
   * @param recipients finds who to write to
   * @param settings where replies go
   * @param updates tells of a cancellation without a refund
   * @param mailer renders and sends the email
   * @param transactions reads the order and issues a guest's link before the email is sent
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  OrderRefundMailer(
      RefundNotices refunds,
      OrderLookup orders,
      LocationProfiles locations,
      OrderRecipients recipients,
      OrderEmailSettings settings,
      OrderStatusMailer updates,
      Mailer mailer,
      TransactionTemplate transactions) {
    this.refunds = refunds;
    this.orders = orders;
    this.locations = locations;
    this.recipients = recipients;
    this.settings = settings;
    this.updates = updates;
    this.mailer = mailer;
    this.transactions = transactions;
  }

  /**
   * Sends the email about a refund, in the bound tenant.
   *
   * @param orderId the order
   * @param refundId the refund
   * @param cancelled whether it also says that the order is cancelled; it then says only that when
   *     the refund failed meanwhile or is not for the guest to hear of from the restaurant
   */
  public void send(UUID orderId, UUID refundId, boolean cancelled) {
    Optional<RefundNotice> refund = refunds.find(refundId);
    if (refund.isPresent()) {
      // TransactionTemplate.execute is declared nullable; prepare never returns null.
      Objects.requireNonNullElse(
              transactions.execute(tx -> prepare(refund.get(), cancelled)),
              Optional.<MailMessage>empty())
          .ifPresent(mailer::send);
    } else if (cancelled) {
      updates.send(orderId, OrderStatus.CANCELLED);
    }
  }

  private Optional<MailMessage> prepare(RefundNotice refund, boolean cancelled) {
    Optional<OrderView> found = orders.find(refund.orderId());
    if (found.isEmpty()) {
      return Optional.empty();
    }
    OrderView order = found.get();
    Optional<LocationProfile> location = locations.find(order.locationId());
    if (!location.map(LocationProfile::sendsOrderEmails).orElse(true)) {
      return Optional.empty();
    }
    Optional<Recipient> recipient = recipients.of(order);
    if (recipient.isEmpty()) {
      return Optional.empty();
    }
    Map<String, Object> variables = new HashMap<>();
    variables.put("name", recipient.get().name());
    variables.put("orderNumber", order.orderNumber());
    variables.put("locationName", location.map(LocationProfile::name).orElse(""));
    variables.put("placedAt", OrderConfirmationMailer.placedAt(order, location));
    variables.put("cancelled", cancelled);
    variables.put("inFull", refund.paidBackInFull());
    variables.put("items", items(order, refund.units()));
    variables.put("amount", money(refund.amount()));
    variables.put("way", way(refund));
    variables.put("rows", rows(order.totals(), refund));
    variables.put("byCard", refund.way() == Way.CARD);
    variables.put("link", recipient.get().link().orElse(""));
    String subject = cancelled ? "Your order %s is cancelled and refunded" : "Refund for order %s";
    return Optional.of(
        MailMessage.toGuest(
            recipient.get().email(),
            subject.formatted(order.orderNumber()),
            "order-refund",
            variables,
            settings.forLocation(order.locationId()).replyTo().orElse(null)));
  }

  /** The dishes an item refund is about, such as "1 × Thali plate". */
  private static List<String> items(OrderView order, Map<UUID, Integer> units) {
    return order.lines().stream()
        .filter(line -> units.containsKey(line.id()))
        .map(line -> "%d × %s".formatted(units.get(line.id()), line.itemName()))
        .toList();
  }

  /** What the order came to, and everything that went back when this is not all of it. */
  private static List<Map<String, String>> rows(OrderView.Totals totals, RefundNotice refund) {
    List<Map<String, String>> rows = new ArrayList<>();
    if (totals.refunded().isGreaterThan(refund.amount())) {
      rows.add(Map.of("label", "Refunded in total", "amount", money(totals.refunded())));
    }
    rows.add(Map.of("label", "Order total", "amount", money(totals.total())));
    return List.copyOf(rows);
  }

  private static String way(RefundNotice refund) {
    return switch (refund.way()) {
      case CARD -> refund.card().orElse("The way you paid");
      case CARD_MACHINE -> "Your card";
      case CASH -> "Cash at the counter";
      case GIFT_CARD -> "Your gift card";
      case OTHER -> "The way you paid";
    };
  }

  private static String money(Money money) {
    return EmailMoney.format(money.amount(), money.currency());
  }
}

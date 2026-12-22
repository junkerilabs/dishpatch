package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.application.OrderRecipients.Recipient;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.notification.domain.StatusEmail;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Emails a customer when their order is accepted, ready to pick up, out for delivery or cancelled
 * (KAN-106), when its location sends that update. A signed-in customer who turned order updates off
 * still hears about a cancellation, because it changes what they pay. Each email shows when the
 * order was placed, in the location's time zone.
 */
@Service
public class OrderStatusMailer {

  private static final Map<StatusEmail, String> SUBJECTS =
      Map.of(
          StatusEmail.CONFIRMED, "Your order %s is accepted",
          StatusEmail.READY, "Your order %s is ready to pick up",
          StatusEmail.OUT_FOR_DELIVERY, "Your order %s is on its way",
          StatusEmail.CANCELLED, "Your order %s is cancelled");

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final OrderRecipients recipients;
  private final OrderEmailSettings settings;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param orders reads the order
   * @param locations reads the location's name
   * @param recipients finds who to write to
   * @param settings what the location sends and what the customer chose
   * @param mailer renders and sends the email
   */
  OrderStatusMailer(
      OrderLookup orders,
      LocationProfiles locations,
      OrderRecipients recipients,
      OrderEmailSettings settings,
      Mailer mailer) {
    this.orders = orders;
    this.locations = locations;
    this.recipients = recipients;
    this.settings = settings;
    this.mailer = mailer;
  }

  /**
   * Sends the update for an order's move to a status, in the bound tenant.
   *
   * @param orderId the order
   * @param status the status it moved to
   */
  @Transactional
  public void send(UUID orderId, OrderStatus status) {
    Optional<OrderView> found = orders.find(orderId);
    if (found.isEmpty()) {
      return;
    }
    OrderView order = found.get();
    Choice choice = settings.forLocation(order.locationId());
    Optional<StatusEmail> email = choice.emailFor(status);
    if (email.isEmpty()) {
      return;
    }
    Optional<LocationProfile> location = locations.find(order.locationId());
    if (email.get().optional() && !location.map(LocationProfile::sendsOrderEmails).orElse(true)) {
      return;
    }
    Optional<Recipient> recipient = recipients.of(order);
    if (recipient.isEmpty() || turnedOff(recipient.get(), email.get())) {
      return;
    }
    mailer.send(
        new MailMessage(
            recipient.get().email(),
            SUBJECTS.get(email.get()).formatted(order.orderNumber()),
            "order-status",
            Map.of(
                "name", recipient.get().name(),
                "orderNumber", order.orderNumber(),
                "locationName", location.map(LocationProfile::name).orElse(""),
                "placedAt", OrderConfirmationMailer.placedAt(order, location),
                "update", email.get().name(),
                "link", recipient.get().link().orElse("")),
            choice.replyTo().orElse(null)));
  }

  private boolean turnedOff(Recipient recipient, StatusEmail email) {
    return email.optional()
        && recipient.customerId().map(id -> !settings.wantsOrderUpdates(id)).orElse(false);
  }
}

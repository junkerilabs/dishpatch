package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.application.OrderRecipients.Recipient;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.notification.domain.StatusEmail;
import dev.manish.dishpatch.notification.domain.TimeEmail;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Emails a customer when their order is accepted, ready to pick up, out for delivery or cancelled
 * (KAN-106), when its location sends that update. A signed-in customer who turned order updates off
 * still hears about a cancellation, because it changes what they pay. A location that turned its
 * order emails off sends none of these. Each email shows when the order was placed, in the
 * location's time zone. An order for a later time also gets an email when staff move it, and a
 * reminder (KAN-301).
 */
@Service
public class OrderStatusMailer {

  private static final Map<StatusEmail, String> SUBJECTS =
      Map.of(
          StatusEmail.CONFIRMED, "Your order %s is accepted",
          StatusEmail.READY, "Your order %s is ready to pick up",
          StatusEmail.OUT_FOR_DELIVERY, "Your order %s is on its way",
          StatusEmail.CANCELLED, "Your order %s is cancelled");

  private static final Map<TimeEmail, String> TIME_SUBJECTS =
      Map.of(
          TimeEmail.MOVED, "Your order %s has a new time",
          TimeEmail.REMINDER, "Your order %s is coming up");

  /** The statuses in which an order's time still matters to its customer. */
  private static final Set<OrderStatus> UNDER_WAY =
      EnumSet.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PREPARING);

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
   * @param locations reads the location's name
   * @param recipients finds who to write to
   * @param settings what the location sends and what the customer chose
   * @param mailer renders and sends the email
   * @param transactions reads the order and issues a guest's link before the email is sent
   */
  OrderStatusMailer(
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
   * Sends the update for an order's move to a status, in the bound tenant.
   *
   * @param orderId the order
   * @param status the status it moved to
   */
  public void send(UUID orderId, OrderStatus status) {
    // The email goes out after the transaction commits, so a slow mail server holds no connection.
    // TransactionTemplate.execute is declared nullable; prepare never returns null.
    Objects.requireNonNullElse(
            transactions.execute(tx -> prepare(orderId, status)), Optional.<MailMessage>empty())
        .ifPresent(mailer::send);
  }

  /**
   * Sends an email about the time of an order for later, in the bound tenant. Nothing is sent once
   * the order has another time, is over or is still unpaid.
   *
   * @param task the order, the email and the time it is about
   */
  public void sendTime(OrderTimeEmailTask task) {
    Objects.requireNonNullElse(
            transactions.execute(tx -> prepareTime(task)), Optional.<MailMessage>empty())
        .ifPresent(mailer::send);
  }

  private Optional<MailMessage> prepareTime(OrderTimeEmailTask task) {
    Optional<OrderView> found =
        orders
            .find(task.orderId())
            .filter(order -> order.requestedTime().filter(task.requestedTime()::equals).isPresent())
            .filter(order -> UNDER_WAY.contains(order.status()))
            .filter(order -> order.payment() != OrderView.Payment.AWAITING_CARD_PAYMENT);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    return message(
        found.get(),
        task.email().name(),
        TIME_SUBJECTS.get(task.email()),
        task.email() == TimeEmail.REMINDER,
        settings.forLocation(found.get().locationId()));
  }

  private Optional<MailMessage> prepare(UUID orderId, OrderStatus status) {
    Optional<OrderView> found = orders.find(orderId);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    OrderView order = found.get();
    Choice choice = settings.forLocation(order.locationId());
    Optional<StatusEmail> email = choice.emailFor(status);
    if (email.isEmpty()) {
      return Optional.empty();
    }
    // An update that waited (a retry, or two changes in one poll) is dropped once the order is
    // cancelled, so the customer never hears it is on its way after it was cancelled.
    if (email.get().optional() && order.status() == OrderStatus.CANCELLED) {
      return Optional.empty();
    }
    return message(
        order, email.get().name(), SUBJECTS.get(email.get()), email.get().optional(), choice);
  }

  /** The email, or empty when it is turned off or the customer cannot be reached. */
  private Optional<MailMessage> message(
      OrderView order, String update, String subject, boolean optional, Choice choice) {
    Optional<LocationProfile> location = locations.find(order.locationId());
    if (!location.map(LocationProfile::sendsOrderEmails).orElse(true)) {
      return Optional.empty();
    }
    Optional<Recipient> recipient = recipients.of(order);
    if (recipient.isEmpty() || (optional && turnedOff(recipient.get()))) {
      return Optional.empty();
    }
    return Optional.of(
        MailMessage.toGuest(
            recipient.get().email(),
            subject.formatted(order.orderNumber()),
            "order-status",
            Map.of(
                "name", recipient.get().name(),
                "orderNumber", order.orderNumber(),
                "locationName", location.map(LocationProfile::name).orElse(""),
                "placedAt", OrderConfirmationMailer.placedAt(order, location),
                "requestedTime", OrderConfirmationMailer.requestedTime(order, location),
                "catering", order.catering(),
                "update", update,
                "link", recipient.get().link().orElse("")),
            choice.replyTo().orElse(null)));
  }

  private boolean turnedOff(Recipient recipient) {
    return recipient.customerId().map(id -> !settings.wantsOrderUpdates(id)).orElse(false);
  }
}

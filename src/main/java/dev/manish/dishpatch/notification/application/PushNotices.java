package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.SessionsEnded;
import dev.manish.dishpatch.notification.domain.PushKind;
import dev.manish.dishpatch.notification.domain.PushSender;
import dev.manish.dishpatch.notification.infrastructure.PushPhones;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.DisputeOpened;
import dev.manish.dishpatch.printing.OrderPrintFailed;
import dev.manish.dishpatch.printing.PrinterWentOffline;
import dev.manish.dishpatch.reservation.ReservationBooked;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Plans the messages to phones (KAN-371, KAN-414) inside the transaction of what happened, as the
 * emails are, so a rolled-back change tells nobody and a push service that is down holds nothing
 * up. Without a push service nothing is planned. It also forgets phones once nothing more is meant
 * for them.
 */
@Component
class PushNotices {

  /** A printer that is back within this time was not worth a message. */
  static final Duration OFFLINE_FOR = Duration.ofMinutes(2);

  private final SchedulerClient scheduler;
  private final OrderLookup orders;
  private final PushPhones phones;
  private final boolean sending;
  private final Clock clock;

  /**
   * Creates the planner.
   *
   * @param scheduler db-scheduler's client
   * @param orders reads an order's payment and who took it
   * @param phones the registered phones
   * @param sender the push service, if one is configured
   * @param clock the time source
   */
  PushNotices(
      SchedulerClient scheduler,
      OrderLookup orders,
      PushPhones phones,
      ObjectProvider<PushSender> sender,
      Clock clock) {
    this.scheduler = scheduler;
    this.orders = orders;
    this.phones = phones;
    this.sending = sender.getIfAvailable() != null;
    this.clock = clock;
  }

  /**
   * Tells the team about a new order, unless it waits for a card payment or they took it.
   *
   * @param event the new order
   */
  @EventListener
  void onOrderPlaced(OrderPlaced event) {
    if (sending && isNews(event.orderId()) && !awaitsCard(event.orderId())) {
      plan(PushKind.NEW_ORDER, event.orderId());
    }
  }

  /**
   * Tells the team about an order that waited for its card payment.
   *
   * @param event the payment
   */
  @EventListener
  void onOrderPaid(OrderPaid event) {
    if (sending && isNews(event.orderId())) {
      plan(PushKind.NEW_ORDER, event.orderId());
    }
  }

  /**
   * Tells the diner about a step of their order, and the team about a cancelled one. An order
   * cancelled because its card payment never came was never news to the team, and neither is a step
   * that the order comes to again to the diner (KAN-477).
   *
   * @param event the change
   */
  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    if (sending) {
      PushKind.ofStatus(event.to())
          .filter(kind -> !event.again())
          .ifPresent(kind -> plan(kind, event.orderId()));
      if (event.to() == OrderStatus.CANCELLED && !awaitsCard(event.orderId())) {
        plan(PushKind.CANCELLED_ORDER, event.orderId());
      }
    }
    // A cancelled order's phones are still needed for that last message, which forgets them.
    if (PushKind.nothingFollows(event.to()) && !(sending && event.to() == OrderStatus.CANCELLED)) {
      phones.removeAllOfOrder(event.orderId());
    }
  }

  /**
   * Tells the diner their order has another time.
   *
   * @param event the new time
   */
  @EventListener
  void onOrderTimeChanged(OrderTimeChanged event) {
    plan(
        PushKind.ORDER_TIME_CHANGED,
        event.orderId(),
        "%s-%s-%s".formatted(event.orderId(), PushKind.ORDER_TIME_CHANGED, event.requestedTime()),
        clock.instant(),
        event.requestedTime());
  }

  /**
   * Tells the team about a booking a guest made. One they wrote down themselves is no news.
   *
   * @param event the booking
   */
  @EventListener
  void onReservationBooked(ReservationBooked event) {
    if (event.byGuest()) {
      plan(PushKind.NEW_RESERVATION, event.reservationId());
    }
  }

  /**
   * Tells the owners about a dispute.
   *
   * @param event the dispute
   */
  @EventListener
  void onDisputeOpened(DisputeOpened event) {
    plan(PushKind.CARD_DISPUTE, event.disputeId());
  }

  /**
   * Tells the team that an order did not print.
   *
   * @param event the order
   */
  @EventListener
  void onOrderPrintFailed(OrderPrintFailed event) {
    plan(PushKind.PRINT_FAILED, event.orderId());
  }

  /**
   * Tells the team about a printer, if it is still offline a little later.
   *
   * @param event the printer
   */
  @EventListener
  void onPrinterWentOffline(PrinterWentOffline event) {
    plan(
        PushKind.PRINTER_OFFLINE,
        event.printerId(),
        "%s-%s".formatted(event.printerId(), PushKind.PRINTER_OFFLINE),
        clock.instant().plus(OFFLINE_FOR),
        null);
  }

  /**
   * Forgets the phones of someone whose every session was ended: they signed out everywhere, or
   * their password, role or account changed. The app registers again at the next sign-in.
   *
   * @param event the person
   */
  @EventListener
  void onSessionsEnded(SessionsEnded event) {
    phones.removeAllOf(event.userId());
  }

  /** Whether the customer placed it themselves; staff know of the orders they took. */
  private boolean isNews(UUID orderId) {
    return orders.find(orderId).filter(order -> order.source().takenBy().isEmpty()).isPresent();
  }

  private boolean awaitsCard(UUID orderId) {
    return orders
        .find(orderId)
        .filter(order -> order.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT)
        .isPresent();
  }

  private void plan(PushKind kind, UUID subjectId) {
    plan(kind, subjectId, "%s-%s".formatted(subjectId, kind), clock.instant(), null);
  }

  private void plan(
      PushKind kind, UUID subjectId, String taskId, Instant at, Instant requestedTime) {
    if (sending) {
      scheduler.scheduleIfNotExists(
          PushTask.TASK
              .instance(taskId)
              .data(PushTask.of(kind, subjectId, at, requestedTime))
              .scheduledTo(at));
    }
  }
}

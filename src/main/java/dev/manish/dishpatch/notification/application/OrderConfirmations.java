package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.notification.domain.StatusEmail;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderView;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules each order's confirmation email inside the transaction that wrote the order, or that
 * recorded its card payment (ADR 0013), so a rolled-back change sends nothing. The task's id is the
 * order's, so the same event seen twice still schedules one task. An order paid by card is
 * confirmed only once its payment arrives ({@link OrderPaid}); its placement schedules nothing, so
 * a placement task that is already running can never stand in for the paid one. A cash order is
 * confirmed when it is placed. Status updates (KAN-106) are scheduled the same way, one task per
 * order and status.
 */
@Component
class OrderConfirmations {

  private final SchedulerClient scheduler;
  private final OrderLookup orders;
  private final Clock clock;

  /**
   * Creates the scheduler of confirmations.
   *
   * @param scheduler db-scheduler's client
   * @param orders reads the new order's payment
   * @param clock the time source
   */
  OrderConfirmations(SchedulerClient scheduler, OrderLookup orders, Clock clock) {
    this.scheduler = scheduler;
    this.orders = orders;
    this.clock = clock;
  }

  /**
   * Schedules the confirmation of a new order, unless it waits for a card payment.
   *
   * @param event the new order
   */
  @EventListener
  void onOrderPlaced(OrderPlaced event) {
    boolean awaitingCard =
        orders
            .find(event.orderId())
            .map(order -> order.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT)
            .orElse(false);
    if (!awaitingCard) {
      schedule(event.orderId());
    }
  }

  /**
   * Schedules the confirmation of an order whose card payment just arrived.
   *
   * @param event the payment
   */
  @EventListener
  void onOrderPaid(OrderPaid event) {
    schedule(event.orderId());
  }

  /**
   * Schedules the customer's update about a status change the location may email about. The task's
   * id is the order and the status, so the same change seen twice sends one email.
   *
   * @param event the change
   */
  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    if (StatusEmail.of(event.to()).isPresent()) {
      scheduler.scheduleIfNotExists(
          OrderStatusEmailTask.TASK
              .instance("%s-%s".formatted(event.orderId(), event.to()))
              .data(OrderStatusEmailTask.of(event.orderId(), event.to()))
              .scheduledTo(clock.instant()));
    }
  }

  private void schedule(UUID orderId) {
    scheduler.scheduleIfNotExists(
        OrderConfirmationTask.TASK
            .instance(orderId.toString())
            .data(OrderConfirmationTask.of(orderId))
            .scheduledTo(clock.instant()));
  }
}

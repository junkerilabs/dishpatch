package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.StatusEmail;
import dev.manish.dishpatch.notification.domain.TimeEmail;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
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
 * order and status, and so are the emails about an order for a later time (KAN-301).
 */
@Component
class OrderConfirmations {

  /** How long before its time the customer is reminded of an order, as Toast does. */
  static final Duration REMINDER_LEAD = Duration.ofDays(1);

  /** Only an order placed more than this ahead gets a reminder. */
  static final Duration REMINDER_MIN_AHEAD = Duration.ofDays(2);

  private final SchedulerClient scheduler;
  private final OrderLookup orders;
  private final OrderRefundEmails refunds;
  private final Clock clock;

  /**
   * Creates the scheduler of confirmations.
   *
   * @param scheduler db-scheduler's client
   * @param orders reads the new order's payment
   * @param refunds tells of a cancellation, together with its refund
   * @param clock the time source
   */
  OrderConfirmations(
      SchedulerClient scheduler, OrderLookup orders, OrderRefundEmails refunds, Clock clock) {
    this.scheduler = scheduler;
    this.orders = orders;
    this.refunds = refunds;
    this.clock = clock;
  }

  /**
   * Schedules the confirmation of a new order, unless it waits for a card payment.
   *
   * @param event the new order
   */
  @EventListener
  void onOrderPlaced(OrderPlaced event) {
    Optional<OrderView> order = orders.find(event.orderId());
    boolean awaitingCard =
        order
            .map(placed -> placed.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT)
            .orElse(false);
    if (!awaitingCard) {
      scheduleConfirmation(event.orderId());
      order.ifPresent(this::scheduleReminder);
    }
  }

  /**
   * Schedules the confirmation of an order whose card payment just arrived.
   *
   * @param event the payment
   */
  @EventListener
  void onOrderPaid(OrderPaid event) {
    scheduleConfirmation(event.orderId());
    orders.find(event.orderId()).ifPresent(this::scheduleReminder);
  }

  /**
   * Tells the customer their order's new time, and reminds them of it when it is far enough ahead.
   * The reminder of the old time drops itself.
   *
   * @param event the new time
   */
  @EventListener
  void onOrderTimeChanged(OrderTimeChanged event) {
    schedule(event.orderId(), TimeEmail.MOVED, event.requestedTime(), clock.instant());
    orders.find(event.orderId()).ifPresent(this::scheduleReminder);
  }

  /**
   * Schedules the customer's update about a status change the location may email about. The task's
   * id is the order and the status, so the same change seen twice sends one email. An order that
   * comes to a status again, as when the kitchen brought its ticket back, sends none (KAN-477).
   *
   * @param event the change
   */
  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    if (event.again()) {
      return;
    }
    if (event.to() == OrderStatus.CANCELLED) {
      refunds.onCancelled(event.orderId());
    } else if (StatusEmail.of(event.to()).isPresent()) {
      scheduler.scheduleIfNotExists(
          OrderStatusEmailTask.TASK
              .instance("%s-%s".formatted(event.orderId(), event.to()))
              .data(OrderStatusEmailTask.of(event.orderId(), event.to()))
              .scheduledTo(clock.instant()));
    }
  }

  /** Plans the reminder of an order wanted long after it was placed, unless its time has passed. */
  private void scheduleReminder(OrderView order) {
    order
        .requestedTime()
        .filter(time -> time.isAfter(order.placedAt().plus(REMINDER_MIN_AHEAD)))
        .filter(time -> time.minus(REMINDER_LEAD).isAfter(clock.instant()))
        .ifPresent(
            time -> schedule(order.id(), TimeEmail.REMINDER, time, time.minus(REMINDER_LEAD)));
  }

  private void schedule(UUID orderId, TimeEmail email, Instant requestedTime, Instant at) {
    scheduler.scheduleIfNotExists(
        OrderTimeEmailTask.TASK
            .instance("%s-%s-%s".formatted(orderId, email, requestedTime))
            .data(OrderTimeEmailTask.of(orderId, email, requestedTime))
            .scheduledTo(at));
  }

  /**
   * Schedules an order's confirmation email again for staff, unless one they asked for is still
   * waiting to go out.
   *
   * @param orderId the order
   */
  void scheduleReceipt(UUID orderId) {
    scheduleOnce(OrderConfirmationTask.RECEIPT, orderId);
  }

  private void scheduleConfirmation(UUID orderId) {
    scheduleOnce(OrderConfirmationTask.TASK, orderId);
  }

  private void scheduleOnce(TaskDescriptor<OrderConfirmationTask> task, UUID orderId) {
    scheduler.scheduleIfNotExists(
        task.instance(orderId.toString())
            .data(OrderConfirmationTask.of(orderId))
            .scheduledTo(clock.instant()));
  }
}

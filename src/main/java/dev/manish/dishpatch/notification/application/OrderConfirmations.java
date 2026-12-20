package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules each order's confirmation email inside the transaction that wrote the order, or that
 * recorded its card payment (ADR 0013), so a rolled-back change sends nothing. The task's id is the
 * order's, so the same event seen twice still schedules one task. An order paid by card is
 * confirmed once its payment arrives; the task at placement finds it unpaid and sends nothing.
 */
@Component
class OrderConfirmations {

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the scheduler of confirmations.
   *
   * @param scheduler db-scheduler's client
   * @param clock the time source
   */
  OrderConfirmations(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the confirmation of a new order.
   *
   * @param event the new order
   */
  @EventListener
  void onOrderPlaced(OrderPlaced event) {
    schedule(event.orderId());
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

  private void schedule(UUID orderId) {
    scheduler.scheduleIfNotExists(
        OrderConfirmationTask.TASK
            .instance(orderId.toString())
            .data(OrderConfirmationTask.of(orderId))
            .scheduledTo(clock.instant()));
  }
}

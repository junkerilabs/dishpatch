package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the payment module's worker tasks in the transaction that calls for them, so work that
 * commits is always followed up and work that rolls back never is (ADR 0013). Scheduling lives
 * here, apart from the services the tasks run, so no task depends on the scheduler that runs it.
 */
@Component
class PaymentFollowUps {

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param orders reads cancelled orders
   * @param payments finds a payment that a card reader still asks for
   * @param scheduler schedules the tasks
   * @param clock when the tasks are due
   */
  PaymentFollowUps(
      PayableOrders orders, PaymentRepository payments, SchedulerClient scheduler, Clock clock) {
    this.orders = orders;
    this.payments = payments;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules a recorded refund's send to the provider (KAN-117).
   *
   * @param event the refund
   */
  @EventListener
  void onRefundRecorded(RefundRecorded event) {
    scheduler.scheduleIfNotExists(
        RefundSubmitTask.TASK
            .instance(event.refundId().toString())
            .data(RefundSubmitTask.of(event.refundId()))
            .scheduledTo(clock.instant()));
  }

  /**
   * Schedules the end of a cancelled online order's card payment (KAN-253), or of one that a card
   * reader still asks the guest for (KAN-374). A repeat schedules nothing more, since there is one
   * task per order.
   *
   * @param event the status change
   */
  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    if (event.to() != OrderStatus.CANCELLED
        || (orders.find(event.orderId()).filter(PayableOrder::payableOnline).isEmpty()
            && payments.findOnReader(event.orderId()).isEmpty())) {
      return;
    }
    scheduler.scheduleIfNotExists(
        CancelledOrderTask.TASK
            .instance(event.orderId().toString())
            .data(CancelledOrderTask.of(event.orderId()))
            .scheduledTo(clock.instant()));
  }
}

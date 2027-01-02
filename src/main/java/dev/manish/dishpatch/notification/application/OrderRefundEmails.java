package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.RefundNotices;
import dev.manish.dishpatch.payment.RefundSucceeded;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the email about each refund, and the one about a cancellation, in the transaction that
 * recorded it (ADR 0013). A refund that went through is reported once, and its task's id is the
 * refund's, so it is told once.
 *
 * <p>A cancelled order that is refunded is told in one email. The refund of an online order follows
 * its cancellation, and at a till the money goes back first, so whichever comes first waits {@link
 * #TOGETHER} for the other, which then sends the email that is waiting with both in it. Changing a
 * waiting task fails once it runs, so what the second has to say is either in that email or in one
 * of its own, and never in both.
 */
@Component
class OrderRefundEmails {

  /** How long the first of a cancellation and its refund waits for the other. */
  static final Duration TOGETHER = Duration.ofMinutes(2);

  private final SchedulerClient scheduler;
  private final OrderLookup orders;
  private final RefundNotices refunds;
  private final Clock clock;

  /**
   * Creates the scheduler of refund emails.
   *
   * @param scheduler db-scheduler's client
   * @param orders reads the order
   * @param refunds reads the order's refunds
   * @param clock the time source
   */
  OrderRefundEmails(
      SchedulerClient scheduler, OrderLookup orders, RefundNotices refunds, Clock clock) {
    this.scheduler = scheduler;
    this.orders = orders;
    this.refunds = refunds;
    this.clock = clock;
  }

  /**
   * Schedules the email about a refund.
   *
   * @param event the refund
   */
  @EventListener
  void onRefundSucceeded(RefundSucceeded event) {
    boolean cancelled =
        orders
            .find(event.orderId())
            .filter(order -> order.status() == OrderStatus.CANCELLED)
            .isPresent();
    if (cancelled
        && scheduler.tryReschedule(
            OrderStatusEmailTask.cancellation(event.orderId()),
            clock.instant(),
            OrderStatusEmailTask.withRefund(event.orderId(), event.refundId()))) {
      return;
    }
    Instant at =
        event.paidBackInFull() && !cancelled ? clock.instant().plus(TOGETHER) : clock.instant();
    scheduler.scheduleIfNotExists(
        OrderRefundEmailTask.TASK
            .instance(event.refundId().toString())
            .data(OrderRefundEmailTask.of(event.orderId(), event.refundId(), false))
            .scheduledTo(at));
  }

  /**
   * Schedules the email about a cancellation.
   *
   * @param orderId the cancelled order
   */
  void onCancelled(UUID orderId) {
    boolean told =
        refunds
            .latest(orderId)
            .filter(refundId ->
                scheduler.tryReschedule(
                    OrderRefundEmailTask.TASK.instanceId(refundId.toString()),
                    clock.instant(),
                    OrderRefundEmailTask.of(orderId, refundId, true)))
            .isPresent();
    if (told) {
      return;
    }
    boolean paid =
        orders
            .find(orderId)
            .filter(order ->
                order.payment() == OrderView.Payment.PAID
                    || order.payment() == OrderView.Payment.PARTIALLY_REFUNDED)
            .isPresent();
    scheduler.scheduleIfNotExists(
        OrderStatusEmailTask.TASK
            .instance(OrderStatusEmailTask.cancellation(orderId).getId())
            .data(OrderStatusEmailTask.of(orderId, OrderStatus.CANCELLED))
            .scheduledTo(paid ? clock.instant().plus(TOGETHER) : clock.instant()));
  }
}

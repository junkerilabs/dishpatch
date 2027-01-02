package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.RefundNotices;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** One email per refund, and one for a cancellation and its refund, whichever comes first. */
class OrderRefundEmailsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final Instant LATER = NOW.plus(OrderRefundEmails.TOGETHER);
  private static final UUID REFUND = UUID.randomUUID();

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final RefundNotices refunds = mock(RefundNotices.class);
  private final OrderRefundEmails emails =
      new OrderRefundEmails(scheduler, orders, refunds, Clock.fixed(NOW, ZoneOffset.UTC));
  private final TenantContext.Scope tenant = TenantContext.open(UUID.randomUUID());

  @AfterEach
  void leaveTenant() {
    tenant.close();
  }

  @Test
  void partRefund_isToldAtOnce_byTheTaskNamedForIt() {
    OrderView order = order(OrderStatus.CONFIRMED, OrderView.Payment.PARTIALLY_REFUNDED);

    emails.onRefundSucceeded(refunded(order, false));

    SchedulableInstance<?> task = scheduled();
    assertThat(task.getTaskInstance().getTaskName()).isEqualTo("notification-order-refund");
    assertThat(task.getTaskInstance().getId()).isEqualTo(REFUND.toString());
    assertThat(task.getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void fullRefund_waitsForCancellation_whichThenTellsBoth() {
    OrderView order = order(OrderStatus.CONFIRMED, OrderView.Payment.REFUNDED);

    emails.onRefundSucceeded(refunded(order, true));
    assertThat(scheduled().getNextExecutionTime(NOW)).isEqualTo(LATER);

    when(refunds.latest(order.id())).thenReturn(Optional.of(REFUND));
    when(scheduler.tryReschedule(any(TaskInstanceId.class), any(Instant.class), any()))
        .thenReturn(true);
    emails.onCancelled(order.id());

    ArgumentCaptor<TaskInstanceId> task = ArgumentCaptor.forClass(TaskInstanceId.class);
    ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
    verify(scheduler).tryReschedule(task.capture(), eq(NOW), data.capture());
    assertThat(task.getValue().getId()).isEqualTo(REFUND.toString());
    assertThat(data.getValue())
        .isInstanceOfSatisfying(
            OrderRefundEmailTask.class, told -> assertThat(told.cancelled()).isTrue());
    // Still only the refund's own task.
    scheduled();
  }

  @Test
  void paidOrdersCancellation_waitsForItsRefund_whichJoinsIt() {
    OrderView order = order(OrderStatus.CANCELLED, OrderView.Payment.PAID);
    when(refunds.latest(order.id())).thenReturn(Optional.empty());

    emails.onCancelled(order.id());
    SchedulableInstance<?> waiting = scheduled();
    assertThat(waiting.getTaskInstance().getTaskName()).isEqualTo("notification-order-status");
    assertThat(waiting.getNextExecutionTime(NOW)).isEqualTo(LATER);

    when(scheduler.tryReschedule(any(TaskInstanceId.class), any(Instant.class), any()))
        .thenReturn(true);
    emails.onRefundSucceeded(refunded(order, true));

    ArgumentCaptor<TaskInstanceId> task = ArgumentCaptor.forClass(TaskInstanceId.class);
    ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
    verify(scheduler).tryReschedule(task.capture(), eq(NOW), data.capture());
    assertThat(task.getValue().getId()).isEqualTo(waiting.getTaskInstance().getId());
    assertThat(data.getValue())
        .isInstanceOfSatisfying(
            OrderStatusEmailTask.class, told -> assertThat(told.refundId()).isEqualTo(REFUND));
    // No email of the refund's own.
    scheduled();
  }

  @Test
  void refundAfterTheCancellationWasTold_getsItsOwnEmailAtOnce() {
    OrderView order = order(OrderStatus.CANCELLED, OrderView.Payment.REFUNDED);

    emails.onRefundSucceeded(refunded(order, true));

    SchedulableInstance<?> task = scheduled();
    assertThat(task.getTaskInstance().getTaskName()).isEqualTo("notification-order-refund");
    assertThat(task.getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void cancellationOfAnUnpaidOrder_isToldAtOnce() {
    OrderView order = order(OrderStatus.CANCELLED, OrderView.Payment.CASH_DUE);
    when(refunds.latest(order.id())).thenReturn(Optional.empty());

    emails.onCancelled(order.id());

    assertThat(scheduled().getNextExecutionTime(NOW)).isEqualTo(NOW);
    verify(scheduler, never()).tryReschedule(any(TaskInstanceId.class), any(Instant.class), any());
  }

  private OrderView order(OrderStatus status, OrderView.Payment payment) {
    OrderView order =
        OrderStatusMailerTest.withStatus(
            OrderConfirmationMailerTest.withPayment(
                OrderConfirmationMailerTest.order(Optional.empty(), Optional.empty(), "0.00"),
                payment),
            status);
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    return order;
  }

  private static RefundSucceeded refunded(OrderView order, boolean inFull) {
    return new RefundSucceeded(
        REFUND, order.id(), order.locationId(), Money.of("5.00", "USD"), inFull);
  }

  private SchedulableInstance<?> scheduled() {
    ArgumentCaptor<SchedulableInstance<?>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(scheduled.capture());
    return scheduled.getValue();
  }
}

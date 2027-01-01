package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaymentFollowUpsTest {

  private static final Instant NOW = Instant.parse("2026-12-22T16:00:00Z");

  private final UUID orderId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final PayableOrders orders = mock(PayableOrders.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final PaymentFollowUps followUps =
      new PaymentFollowUps(orders, payments, scheduler, Clock.fixed(NOW, ZoneOffset.UTC));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void recordedRefunds_areSentToTheProviderNow() {
    UUID refundId = UUID.randomUUID();

    followUps.onRefundRecorded(new RefundRecorded(refundId));

    SchedulableInstance<?> task = scheduled();
    assertThat(task.getTaskName()).isEqualTo(RefundSubmitTask.TASK.getTaskName());
    assertThat(task.getId()).isEqualTo(refundId.toString());
    assertThat(task.getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void cancellingAnOnlineOrder_schedulesItsFollowUpForNow() {
    order(true);

    followUps.onOrderStatusChanged(changed(OrderStatus.CANCELLED));

    SchedulableInstance<?> task = scheduled();
    assertThat(task.getTaskName()).isEqualTo(CancelledOrderTask.TASK.getTaskName());
    assertThat(task.getId()).isEqualTo(orderId.toString());
    assertThat(((CancelledOrderTask) task.getTaskInstance().getData()).orderId())
        .isEqualTo(orderId);
    assertThat(task.getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void otherChanges_andCashOrders_scheduleNothing() {
    order(true);
    followUps.onOrderStatusChanged(changed(OrderStatus.CONFIRMED));

    order(false);
    followUps.onOrderStatusChanged(changed(OrderStatus.CANCELLED));

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  private SchedulableInstance<?> scheduled() {
    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> task =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(task.capture());
    return task.getValue();
  }

  private void order(boolean online) {
    when(orders.find(orderId))
        .thenReturn(
            Optional.of(
                new PayableOrder(
                    orderId,
                    locationId,
                    "MS-1",
                    Optional.empty(),
                    OrderStatus.CANCELLED,
                    online,
                    false,
                    Money.of("2.50", "USD"))));
  }

  private OrderStatusChanged changed(OrderStatus to) {
    return new OrderStatusChanged(orderId, locationId, OrderStatus.PENDING, to, NOW);
  }
}

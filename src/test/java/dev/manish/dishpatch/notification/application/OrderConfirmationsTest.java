package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderConfirmationsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final OrderConfirmations confirmations =
      new OrderConfirmations(scheduler, orders, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void cashOrder_isConfirmedWhenPlaced_withOneTaskNamedForIt() {
    OrderView cash = placed(OrderView.Payment.CASH_DUE);
    UUID tenant = UUID.randomUUID();
    OrderPlaced event = new OrderPlaced(cash.id(), cash.locationId(), NOW);

    try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
      confirmations.onOrderPlaced(event);
      confirmations.onOrderPlaced(event);
    }

    List<SchedulableInstance<OrderConfirmationTask>> scheduled = scheduled(2);
    assertThat(scheduled)
        .extracting(i -> i.getTaskInstance().getId())
        .containsOnly(cash.id().toString());
    assertThat(scheduled.get(0).getTaskInstance().getData().tenantId()).isEqualTo(tenant);
    assertThat(scheduled.get(0).getTaskInstance().getTaskName())
        .isEqualTo("notification-order-confirmation");
  }

  @Test
  void cardOrder_isConfirmedOnlyWhenItsPaymentArrives() {
    OrderView card = placed(OrderView.Payment.AWAITING_CARD_PAYMENT);

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.onOrderPlaced(new OrderPlaced(card.id(), card.locationId(), NOW));
      verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));

      OrderPaid paid = new OrderPaid(card.id(), card.locationId());
      confirmations.onOrderPaid(paid);
      confirmations.onOrderPaid(paid);
    }

    assertThat(scheduled(2))
        .extracting(i -> i.getTaskInstance().getId())
        .containsOnly(card.id().toString());
  }

  private OrderView placed(OrderView.Payment payment) {
    OrderView order =
        OrderConfirmationMailerTest.withPayment(
            OrderConfirmationMailerTest.order(Optional.empty(), Optional.empty(), "0.00"), payment);
    when(orders.find(order.id())).thenReturn(Optional.of(order));
    return order;
  }

  private List<SchedulableInstance<OrderConfirmationTask>> scheduled(int times) {
    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<OrderConfirmationTask>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(times)).scheduleIfNotExists(scheduled.capture());
    return scheduled.getAllValues();
  }
}

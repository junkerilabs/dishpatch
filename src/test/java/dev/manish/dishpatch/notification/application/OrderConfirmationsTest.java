package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderConfirmationsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  @Test
  void eachOrder_getsOneTaskNamedForIt_soRepeatedEventsAddNothing() {
    SchedulerClient scheduler = mock(SchedulerClient.class);
    OrderConfirmations confirmations =
        new OrderConfirmations(scheduler, Clock.fixed(NOW, ZoneOffset.UTC));
    UUID tenant = UUID.randomUUID();
    OrderPlaced placed = new OrderPlaced(UUID.randomUUID(), UUID.randomUUID(), NOW);

    try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
      confirmations.onOrderPlaced(placed);
      confirmations.onOrderPlaced(placed);
      confirmations.onOrderPaid(new OrderPaid(placed.orderId(), placed.locationId()));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<OrderConfirmationTask>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(3)).scheduleIfNotExists(scheduled.capture());
    List<SchedulableInstance<OrderConfirmationTask>> both = scheduled.getAllValues();
    assertThat(both)
        .extracting(i -> i.getTaskInstance().getId())
        .containsOnly(placed.orderId().toString());
    assertThat(both.get(0).getTaskInstance().getData().tenantId()).isEqualTo(tenant);
    assertThat(both.get(0).getTaskInstance().getTaskName())
        .isEqualTo("notification-order-confirmation");
  }
}

package dev.manish.dishpatch.delivery.application;

import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.LOCATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.ORDER;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.order;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderDeliveryChanged;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaidAtTill;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

class DeliveryRequestsTest {

  private static final Instant NOW = Instant.parse("2026-12-26T18:00:00Z");

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final DeliveryRequests requests =
      new DeliveryRequests(scheduler, integrations, orders, Clock.fixed(NOW, ZoneOffset.UTC));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
    given(integrations.isOn(LOCATION, IntegrationProvider.DOORDASH)).willReturn(true);
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderStatus.class,
      names = {"CONFIRMED", "PREPARING", "READY"})
  void acceptedOrder_schedulesOneBookingForTheOrder(OrderStatus accepted) {
    ordered(accepted, OrderView.Payment.PAID, true, Optional.empty());

    changed(OrderStatus.PENDING, accepted);

    SchedulableInstance<?> booking = scheduled();
    assertThat(booking.getTaskInstance().getTaskName())
        .isEqualTo(DeliveryTask.DISPATCH.getTaskName());
    assertThat(booking.getId()).isEqualTo(ORDER.toString());
    assertThat(booking.getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void laterOrder_isBookedWhenTheKitchenStartsIt_andFollowsItsTime() {
    Instant kitchen = NOW.plusSeconds(7200);
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID, true, Optional.of(kitchen));

    changed(OrderStatus.PENDING, OrderStatus.CONFIRMED);
    assertThat(scheduled().getNextExecutionTime(NOW)).isEqualTo(kitchen);

    requests.onOrderTimeChanged(new OrderTimeChanged(ORDER, LOCATION, kitchen));
    verify(scheduler).tryReschedule(any(TaskInstanceId.class), eq(kitchen), any());
    changed(OrderStatus.CONFIRMED, OrderStatus.PREPARING);
    verify(scheduler).tryReschedule(any(TaskInstanceId.class), eq(NOW), any());
  }

  @Test
  void cashPickupOrNotConnected_schedulesNothing() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.CASH_DUE, true, Optional.empty());
    changed(OrderStatus.PENDING, OrderStatus.CONFIRMED);
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID, false, Optional.empty());
    changed(OrderStatus.PENDING, OrderStatus.CONFIRMED);
    given(integrations.isOn(LOCATION, IntegrationProvider.DOORDASH)).willReturn(false);
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID, true, Optional.empty());
    changed(OrderStatus.PENDING, OrderStatus.CONFIRMED);

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  /** One that staff took at a till is accepted before it is paid (KAN-488). */
  @Test
  void deliveryPaidAtTill_isBookedOnceItIsPaid_unlessItWentOutAlready() {
    ordered(OrderStatus.OUT_FOR_DELIVERY, OrderView.Payment.PAID, true, Optional.empty());
    requests.onOrderPaidAtTill(new OrderPaidAtTill(ORDER, LOCATION));
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));

    ordered(OrderStatus.PREPARING, OrderView.Payment.PAID, true, Optional.empty());
    requests.onOrderPaidAtTill(new OrderPaidAtTill(ORDER, LOCATION));

    assertThat(scheduled().getTaskInstance().getTaskName())
        .isEqualTo(DeliveryTask.DISPATCH.getTaskName());
  }

  @Test
  void cancelledOrder_schedulesTheCancel_andSettlesTheBookingStillTrying() {
    ordered(OrderStatus.CANCELLED, OrderView.Payment.PAID, true, Optional.empty());

    changed(OrderStatus.PREPARING, OrderStatus.CANCELLED);

    assertThat(scheduled().getTaskInstance().getTaskName())
        .isEqualTo(DeliveryTask.CANCEL.getTaskName());
    verify(scheduler).tryReschedule(any(TaskInstanceId.class), eq(NOW), any());
  }

  @Test
  void orderCancelledBeforeItWasAccepted_orPickup_hasNothingToCancel() {
    ordered(OrderStatus.CANCELLED, OrderView.Payment.PAID, true, Optional.empty());
    changed(OrderStatus.PENDING, OrderStatus.CANCELLED);
    ordered(OrderStatus.CANCELLED, OrderView.Payment.PAID, false, Optional.empty());
    changed(OrderStatus.PREPARING, OrderStatus.CANCELLED);

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void orderTakenBack_asksForNothing() {
    ordered(OrderStatus.PREPARING, OrderView.Payment.PAID, true, Optional.empty());

    requests.onOrderStatusChanged(
        new OrderStatusChanged(
            ORDER, LOCATION, OrderStatus.READY, OrderStatus.PREPARING, NOW, true, true));

    verifyNoInteractions(scheduler);
  }

  @ParameterizedTest
  @CsvSource({"FAILED, CANCELLED, 1", "FAILED, CONFIRMED, 0", "WAITING_FOR_DRIVER, CANCELLED, 0"})
  void failedBookingOfCancelledOrder_schedulesTheCancel(
      DeliveryStatus delivery, OrderStatus status, int cancels) {
    ordered(status, OrderView.Payment.PAID, true, Optional.empty());

    requests.onDeliveryChanged(new OrderDeliveryChanged(ORDER, LOCATION, delivery.name(), NOW));

    verify(scheduler, times(cancels)).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  private void changed(OrderStatus from, OrderStatus to) {
    requests.onOrderStatusChanged(new OrderStatusChanged(ORDER, LOCATION, from, to, NOW));
  }

  private void ordered(
      OrderStatus status, OrderView.Payment payment, boolean delivery, Optional<Instant> kitchen) {
    given(orders.find(ORDER)).willReturn(Optional.of(order(status, payment, delivery, kitchen)));
  }

  private SchedulableInstance<?> scheduled() {
    ArgumentCaptor<SchedulableInstance<DeliveryTask>> task =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(task.capture());
    return task.getValue();
  }
}

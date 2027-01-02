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
import dev.manish.dishpatch.notification.domain.TimeEmail;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderConfirmationsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final OrderConfirmations confirmations =
      new OrderConfirmations(
          scheduler, orders, mock(OrderRefundEmails.class), Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void cashOrder_isConfirmedWhenPlaced_withOneTaskNamedForIt() {
    OrderView cash = placed(OrderView.Payment.CASH_DUE);
    UUID tenant = UUID.randomUUID();
    OrderPlaced event = new OrderPlaced(cash.id(), cash.locationId(), NOW, OrderChannel.WEBSITE);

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
  void receiptThatStaffSend_hasItsOwnTask_evenWhileTheConfirmationWaits() {
    UUID order = UUID.randomUUID();

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.scheduleReceipt(order);
    }

    List<SchedulableInstance<OrderConfirmationTask>> scheduled = scheduled(1);
    assertThat(scheduled.get(0).getTaskInstance().getTaskName())
        .isEqualTo("notification-order-receipt");
    assertThat(scheduled.get(0).getTaskInstance().getData().orderId()).isEqualTo(order);
  }

  @Test
  void cardOrder_isConfirmedOnlyWhenItsPaymentArrives() {
    OrderView card = placed(OrderView.Payment.AWAITING_CARD_PAYMENT);

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.onOrderPlaced(
          new OrderPlaced(card.id(), card.locationId(), NOW, OrderChannel.WEBSITE));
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

  @Test
  void readyOrder_isEmailedOnce_howeverOftenItComesBackToReady() {
    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.onOrderStatusChanged(
          new OrderStatusChanged(
              ORDER,
              LOCATION,
              OrderStatus.PICKED_UP,
              OrderStatus.READY_FOR_PICKUP,
              NOW,
              true,
              true));
      // The kitchen brought its ticket back, and made it ready once more.
      confirmations.onOrderStatusChanged(
          new OrderStatusChanged(
              ORDER,
              LOCATION,
              OrderStatus.PREPARING,
              OrderStatus.READY_FOR_PICKUP,
              NOW,
              false,
              true));
      verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));

      confirmations.onOrderStatusChanged(
          new OrderStatusChanged(
              ORDER, LOCATION, OrderStatus.PREPARING, OrderStatus.READY_FOR_PICKUP, NOW));
    }
    verify(scheduler).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void orderPlacedMoreThanTwoDaysAhead_isRemindedOneDayBefore_onceItIsConfirmed() {
    Instant wanted = NOW.plus(Duration.ofDays(3));
    OrderView card = wantedAt(wanted, OrderView.Payment.AWAITING_CARD_PAYMENT);

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.onOrderPlaced(
          new OrderPlaced(card.id(), card.locationId(), NOW, OrderChannel.WEBSITE));
      verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
      confirmations.onOrderPaid(new OrderPaid(card.id(), card.locationId()));
    }

    SchedulableInstance<OrderTimeEmailTask> reminder = timeEmails(2).getFirst();
    assertThat(reminder.getTaskInstance().getData().email()).isEqualTo(TimeEmail.REMINDER);
    assertThat(reminder.getTaskInstance().getData().requestedTime()).isEqualTo(wanted);
    assertThat(reminder.getNextExecutionTime(NOW)).isEqualTo(wanted.minus(Duration.ofDays(1)));
  }

  @Test
  void orderPlacedTwoDaysAheadOrLess_getsNoReminder() {
    OrderView cash = wantedAt(NOW.plus(Duration.ofDays(2)), OrderView.Payment.CASH_DUE);

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.onOrderPlaced(
          new OrderPlaced(cash.id(), cash.locationId(), NOW, OrderChannel.WEBSITE));
    }

    assertThat(timeEmails(1)).isEmpty();
  }

  @Test
  void movedOrder_isEmailedNow_andRemindedOfItsNewTime() {
    Instant wanted = NOW.plus(Duration.ofDays(5));
    OrderView order = wantedAt(wanted, OrderView.Payment.PAID);

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      confirmations.onOrderTimeChanged(
          new OrderTimeChanged(order.id(), order.locationId(), wanted));
    }

    List<SchedulableInstance<OrderTimeEmailTask>> emails = timeEmails(2);
    assertThat(emails)
        .extracting(email -> email.getTaskInstance().getData().email())
        .containsExactly(TimeEmail.MOVED, TimeEmail.REMINDER);
    assertThat(emails.getFirst().getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  private OrderView wantedAt(Instant wanted, OrderView.Payment payment) {
    OrderView order = mock(OrderView.class);
    when(order.id()).thenReturn(UUID.randomUUID());
    when(order.locationId()).thenReturn(UUID.randomUUID());
    when(order.placedAt()).thenReturn(NOW);
    when(order.requestedTime()).thenReturn(Optional.of(wanted));
    when(order.payment()).thenReturn(payment);
    UUID id = order.id();
    when(orders.find(id)).thenReturn(Optional.of(order));
    return order;
  }

  /** The time emails among everything scheduled, which holds {@code total} tasks. */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private List<SchedulableInstance<OrderTimeEmailTask>> timeEmails(int total) {
    ArgumentCaptor<SchedulableInstance> all = ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(total)).scheduleIfNotExists(all.capture());
    return all.getAllValues().stream()
        .filter(one -> one.getTaskName().equals(OrderTimeEmailTask.TASK.getTaskName()))
        .map(one -> (SchedulableInstance<OrderTimeEmailTask>) one)
        .toList();
  }
}

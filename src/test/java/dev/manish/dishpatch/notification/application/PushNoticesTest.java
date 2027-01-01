package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.identity.SessionsEnded;
import dev.manish.dishpatch.notification.domain.PushKind;
import dev.manish.dishpatch.notification.domain.PushSender;
import dev.manish.dishpatch.notification.infrastructure.PushPhones;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.DisputeOpened;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.printing.OrderPrintFailed;
import dev.manish.dishpatch.printing.PrinterWentOffline;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class PushNoticesTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final OrderSource AT_THE_TILL =
      OrderSource.till(UUID.randomUUID(), Optional.empty());

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final PushPhones phones = mock(PushPhones.class);
  private final PushNotices notices = notices(Optional.of(mock(PushSender.class)));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void releaseTenant() {
    tenant.close();
  }

  @Test
  void newOrders_areNewsToTheTeam_oncePaid_unlessTheyTookThem() {
    UUID cash = order(OrderView.Payment.CASH_DUE, OrderSource.APP);
    UUID card = order(OrderView.Payment.AWAITING_CARD_PAYMENT, OrderSource.WEBSITE);
    UUID till = order(OrderView.Payment.CASH_DUE, AT_THE_TILL);

    placed(cash);
    placed(card);
    placed(till);
    notices.onOrderPaid(new OrderPaid(till, LOCATION));
    assertThat(planned()).extracting(PushTask::subjectId).containsExactly(cash);

    notices.onOrderPaid(new OrderPaid(card, LOCATION));
    assertThat(planned())
        .extracting(PushTask::kind, PushTask::subjectId)
        .containsExactly(tuple(PushKind.NEW_ORDER, cash), tuple(PushKind.NEW_ORDER, card));
  }

  @Test
  void eachStep_isNewsToTheDiner_andTheTeamHearsOfCancelledOrdersThatWereEverTheirs() {
    UUID paid = order(OrderView.Payment.PAID, OrderSource.WEBSITE);
    final UUID neverPaid = order(OrderView.Payment.AWAITING_CARD_PAYMENT, OrderSource.WEBSITE);

    moved(paid, OrderStatus.CONFIRMED);
    moved(paid, OrderStatus.PREPARING);
    moved(paid, OrderStatus.READY_FOR_PICKUP);
    moved(paid, OrderStatus.CANCELLED);
    moved(neverPaid, OrderStatus.CANCELLED);

    assertThat(planned())
        .extracting(PushTask::kind)
        .containsExactly(
            PushKind.ORDER_ACCEPTED,
            PushKind.ORDER_READY,
            PushKind.ORDER_CANCELLED,
            PushKind.CANCELLED_ORDER,
            PushKind.ORDER_CANCELLED);
    // The last message still needs the guest's phone, and forgets it.
    verify(phones, never()).removeAllOfOrder(any());
  }

  @Test
  void finishedOrders_needNoGuestsPhoneAnyMore() {
    UUID order = order(OrderView.Payment.PAID, OrderSource.WEBSITE);
    moved(order, OrderStatus.PICKED_UP);

    verify(phones).removeAllOfOrder(order);
  }

  @Test
  void eachNewTime_isOneMessage() {
    UUID order = order(OrderView.Payment.PAID, OrderSource.WEBSITE);
    Instant seven = NOW.plus(Duration.ofHours(7));
    notices.onOrderTimeChanged(new OrderTimeChanged(order, LOCATION, seven));
    notices.onOrderTimeChanged(new OrderTimeChanged(order, LOCATION, seven.plusSeconds(900)));

    assertThat(instances())
        .extracting(instance -> instance.getTaskInstance().getId())
        .doesNotHaveDuplicates()
        .allSatisfy(id -> assertThat(id).startsWith(order.toString()));
  }

  @Test
  void bookingsDisputesAndPrinters_areNewsToo_andOfflinePrintersSomewhatLater() {
    UUID printer = UUID.randomUUID();
    notices.onReservationBooked(new ReservationBooked(UUID.randomUUID(), false, true));
    notices.onReservationBooked(new ReservationBooked(UUID.randomUUID(), false, false));
    notices.onDisputeOpened(new DisputeOpened(UUID.randomUUID()));
    notices.onOrderPrintFailed(new OrderPrintFailed(UUID.randomUUID(), LOCATION));
    notices.onPrinterWentOffline(new PrinterWentOffline(printer));

    assertThat(planned())
        .extracting(PushTask::kind)
        .containsExactly(
            PushKind.NEW_RESERVATION,
            PushKind.CARD_DISPUTE,
            PushKind.PRINT_FAILED,
            PushKind.PRINTER_OFFLINE);
    assertThat(instances().getLast().getNextExecutionTime(NOW))
        .isEqualTo(NOW.plus(PushNotices.OFFLINE_FOR));
  }

  @Test
  void withoutPushService_nothingIsPlanned_butPhonesAreStillForgotten() {
    PushNotices off = notices(Optional.empty());
    UUID order = order(OrderView.Payment.PAID, OrderSource.WEBSITE);
    UUID person = UUID.randomUUID();
    off.onOrderPlaced(new OrderPlaced(order, LOCATION, NOW, OrderChannel.WEBSITE));
    off.onOrderStatusChanged(
        new OrderStatusChanged(order, LOCATION, OrderStatus.PENDING, OrderStatus.CANCELLED, NOW));
    off.onDisputeOpened(new DisputeOpened(UUID.randomUUID()));
    off.onSessionsEnded(new SessionsEnded(person));

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
    verify(phones).removeAllOfOrder(order);
    verify(phones).removeAllOf(person);
  }

  @Test
  void dinerHearsOfEachStepOnce_howeverOftenTheOrderComesBackToIt() {
    UUID order = order(OrderView.Payment.PAID, OrderSource.WEBSITE);
    for (boolean undone : List.of(true, false)) {
      notices.onOrderStatusChanged(
          new OrderStatusChanged(
              order,
              LOCATION,
              undone ? OrderStatus.PICKED_UP : OrderStatus.PREPARING,
              OrderStatus.READY_FOR_PICKUP,
              NOW,
              undone,
              true));
    }

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  private PushNotices notices(Optional<PushSender> sender) {
    StaticListableBeanFactory beans = new StaticListableBeanFactory();
    sender.ifPresent(service -> beans.addBean("sender", service));
    ObjectProvider<PushSender> provider = beans.getBeanProvider(PushSender.class);
    return new PushNotices(scheduler, orders, phones, provider, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private UUID order(OrderView.Payment payment, OrderSource source) {
    OrderView order = mock(OrderView.class);
    UUID id = UUID.randomUUID();
    given(order.payment()).willReturn(payment);
    given(order.source()).willReturn(source);
    given(orders.find(id)).willReturn(Optional.of(order));
    return id;
  }

  private void placed(UUID order) {
    notices.onOrderPlaced(new OrderPlaced(order, LOCATION, NOW, OrderChannel.WEBSITE));
  }

  private void moved(UUID order, OrderStatus to) {
    notices.onOrderStatusChanged(
        new OrderStatusChanged(order, LOCATION, OrderStatus.PENDING, to, NOW));
  }

  private List<PushTask> planned() {
    return instances().stream().map(instance -> instance.getTaskInstance().getData()).toList();
  }

  private List<SchedulableInstance<PushTask>> instances() {
    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<PushTask>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, atLeast(1)).scheduleIfNotExists(scheduled.capture());
    return scheduled.getAllValues();
  }
}

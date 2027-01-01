package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.TillMoney;
import dev.manish.dishpatch.payment.CashDrawerUsed;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.domain.TestPrinters;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class PrintRequestsTest {

  private static final Instant NOW = Instant.parse("2026-12-20T01:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID STAFF = UUID.randomUUID();

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final PrintSettings settings = mock(PrintSettings.class);
  private final OrderLookup orders = mock(OrderLookup.class);
  private final PrinterRepository printers = mock(PrinterRepository.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final PrintRequests requests =
      new PrintRequests(
          scheduler, settings, orders, printers, events, Clock.fixed(NOW, ZoneOffset.UTC));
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
  void orderPlaced_whereOrdersPrintOnPlacement_schedulesOneAutomaticTask() {
    printsAutomatically(AutoPrint.ON_PLACED);

    requests.onOrderPlaced(new OrderPlaced(ORDER, LOCATION, NOW, OrderChannel.WEBSITE));

    PrintTask task = scheduled("auto:%s".formatted(ORDER));
    assertThat(task.reason()).isEqualTo(PrintReason.AUTOMATIC);
    assertThat(task.locationId()).isEqualTo(LOCATION);
    assertThat(task.orderId()).isEqualTo(ORDER);
    assertThat(task.document()).isNull();
  }

  @Test
  void orderPlaced_whereOrdersPrintLaterOrNever_schedulesNothing() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);
    requests.onOrderPlaced(new OrderPlaced(ORDER, LOCATION, NOW, OrderChannel.WEBSITE));

    printsAutomatically(AutoPrint.OFF);
    requests.onOrderPlaced(new OrderPlaced(ORDER, LOCATION, NOW, OrderChannel.WEBSITE));

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void orderAccepted_whereOrdersPrintOnAcceptance_schedulesOneAutomaticTask() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);

    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CONFIRMED, NOW));

    assertThat(scheduled("auto:%s".formatted(ORDER)).reason()).isEqualTo(PrintReason.AUTOMATIC);
  }

  @Test
  void orderPlaced_awaitingItsCardPayment_schedulesNothing() {
    printsAutomatically(AutoPrint.ON_PLACED);
    OrderView unpaid = mock(OrderView.class);
    given(unpaid.payment()).willReturn(OrderView.Payment.AWAITING_CARD_PAYMENT);
    given(orders.find(ORDER)).willReturn(Optional.of(unpaid));

    requests.onOrderPlaced(new OrderPlaced(ORDER, LOCATION, NOW, OrderChannel.WEBSITE));

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void cardPaymentRecorded_whereOrdersPrintOnPlacement_schedulesTheSameSingleTask() {
    printsAutomatically(AutoPrint.ON_PLACED);

    requests.onOrderPaid(new OrderPaid(ORDER, LOCATION));

    assertThat(scheduled("auto:%s".formatted(ORDER)).reason()).isEqualTo(PrintReason.AUTOMATIC);
  }

  @Test
  void cardPaymentRecorded_whereOrdersPrintOnAcceptanceOrNever_schedulesNothing() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);
    requests.onOrderPaid(new OrderPaid(ORDER, LOCATION));

    printsAutomatically(AutoPrint.OFF);
    requests.onOrderPaid(new OrderPaid(ORDER, LOCATION));

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void recoveredPayment_movingThePendingOrderStraightToPreparing_schedulesOneAutomaticTask() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);

    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.PREPARING, NOW));

    assertThat(scheduled("auto:%s".formatted(ORDER)).reason()).isEqualTo(PrintReason.AUTOMATIC);
  }

  @Test
  void repeatedAcceptance_asksForTheSameSingleTask() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);
    OrderStatusChanged accepted =
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.PREPARING, NOW);

    requests.onOrderStatusChanged(accepted);
    requests.onOrderStatusChanged(accepted);

    ArgumentCaptor<SchedulableInstance<PrintTask>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(captor.capture());
    assertThat(captor.getAllValues())
        .extracting(SchedulableInstance::getId)
        .containsOnly("auto:%s".formatted(ORDER));
  }

  @ParameterizedTest
  @EnumSource(
      value = AutoPrint.class,
      names = {"ON_PLACED", "ON_ACCEPTED"})
  void paidOrderAcceptedAutomatically_printsOnce_whicheverSettingTheLocationUses(AutoPrint when) {
    printsAutomatically(when);

    // Recording the payment publishes both in one transaction (KAN-306).
    requests.onOrderPaid(new OrderPaid(ORDER, LOCATION));
    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CONFIRMED, NOW));

    assertThat(scheduled("auto:%s".formatted(ORDER)).reason()).isEqualTo(PrintReason.AUTOMATIC);
  }

  @ParameterizedTest
  @EnumSource(
      value = AutoPrint.class,
      names = {"ON_PLACED", "ON_ACCEPTED"})
  void cashOrderAcceptedAutomatically_printsOnce_whicheverSettingTheLocationUses(AutoPrint when) {
    printsAutomatically(when);

    requests.onOrderPlaced(new OrderPlaced(ORDER, LOCATION, NOW, OrderChannel.WEBSITE));
    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CONFIRMED, NOW));

    assertThat(scheduled("auto:%s".formatted(ORDER)).reason()).isEqualTo(PrintReason.AUTOMATIC);
  }

  @Test
  void otherStatusChange_schedulesNothing() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);

    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.CONFIRMED, OrderStatus.PREPARING, NOW));
    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CANCELLED, NOW));

    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void orderTakenBackToPreparing_leavesItsPlannedTicketAlone() {
    wantedLater(NOW);

    requests.onOrderStatusChanged(
        new OrderStatusChanged(
            ORDER, LOCATION, OrderStatus.READY, OrderStatus.PREPARING, NOW, true));

    verifyNoInteractions(scheduler);
  }

  @Test
  void reprint_ofAnOrderAtTheLocation_schedulesItAndAuditsTheRequest() {
    OrderView order = mock(OrderView.class);
    given(order.locationId()).willReturn(LOCATION);
    given(orders.find(ORDER)).willReturn(Optional.of(order));
    given(printers.findAllByLocationId(LOCATION)).willReturn(List.of(claimed("Counter")));

    requests.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF);

    PrintTask task = scheduled("reprint:%s:CUSTOMER_RECEIPT:".formatted(ORDER));
    assertThat(task.reason()).isEqualTo(PrintReason.REPRINT);
    assertThat(task.document()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
    assertThat(task.requestedBy()).isEqualTo(STAFF);
    verify(events)
        .publishEvent(
            new AuditEvent(
                "ORDER_REPRINT_REQUESTED",
                AuditEvent.Outcome.SUCCESS,
                STAFF,
                "order",
                ORDER.toString()));
  }

  @Test
  void paymentReceipt_ofPaymentThatCounts_isScheduled_andAnotherOneIsNotFound() {
    OrderView order = mock(OrderView.class);
    given(order.locationId()).willReturn(LOCATION);
    given(orders.find(ORDER)).willReturn(Optional.of(order));
    TillMoney money = mock(TillMoney.class);
    UUID payment = UUID.randomUUID();
    given(orders.tillMoney(ORDER)).willReturn(Optional.of(money));
    given(money.paid(payment)).willReturn(Optional.of(mock(TillMoney.Paid.class)));
    given(printers.findAllByLocationId(LOCATION)).willReturn(List.of(claimed("Counter")));

    requests.printPaymentReceipt(LOCATION, ORDER, payment, STAFF);

    PrintTask task = scheduled("reprint:%s:CUSTOMER_RECEIPT:".formatted(ORDER));
    assertThat(task.document()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
    assertThat(task.paymentId()).isEqualTo(payment);
    UUID unknown = UUID.randomUUID();
    assertThatThrownBy(() -> requests.printPaymentReceipt(LOCATION, ORDER, unknown, STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  @Test
  void reprint_ofAnOrderAtAnotherLocationOrUnknown_isNotFound() {
    OrderView order = mock(OrderView.class);
    given(order.locationId()).willReturn(UUID.randomUUID());
    given(orders.find(ORDER)).willReturn(Optional.of(order));

    assertThatThrownBy(() -> requests.reprint(LOCATION, ORDER, PrintDocument.KITCHEN_TICKET, STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    assertThatThrownBy(() ->
            requests.reprint(LOCATION, UUID.randomUUID(), PrintDocument.KITCHEN_TICKET, STAFF))
        .isInstanceOf(DomainException.class);
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void reprint_withNoPrinterForTheDocument_isRefused_andSchedulesNothing() {
    OrderView order = mock(OrderView.class);
    given(order.locationId()).willReturn(LOCATION);
    given(orders.find(ORDER)).willReturn(Optional.of(order));
    given(printers.findAllByLocationId(LOCATION))
        .willReturn(List.of(claimed("Counter"), claimed("Bar")));

    assertThatThrownBy(() -> requests.reprint(LOCATION, ORDER, PrintDocument.KITCHEN_TICKET, STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.NO_PRINTER_FOR_DOCUMENT))
        .hasMessageContaining("no kitchen printer");
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  @Test
  void reprintStation_onItsPrinter_schedulesThatPartAlone() {
    Station grill = new Station(UUID.randomUUID(), "Grill");
    madeAt(grill);
    given(printers.findAllByLocationId(LOCATION)).willReturn(List.of(claimed("Counter")));

    requests.reprintStation(LOCATION, ORDER, grill.id(), STAFF);

    PrintTask task = scheduled("reprint:%s:KITCHEN_TICKET:".formatted(ORDER));
    assertThat(task.document()).isEqualTo(PrintDocument.KITCHEN_TICKET);
    assertThat(task.stationId()).isEqualTo(grill.id());
    assertThat(task.requestedBy()).isEqualTo(STAFF);
  }

  @Test
  void reprintStation_thatMakesNothingOfTheOrder_isRefused() {
    madeAt(new Station(UUID.randomUUID(), "Grill"));

    assertThatThrownBy(() -> requests.reprintStation(LOCATION, ORDER, UUID.randomUUID(), STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(OrderErrorCode.STATION_NOT_ON_ORDER));
    verifyNoInteractions(scheduler);
  }

  @Test
  void reprintStation_withReceiptPrintersOnly_isRefused() {
    Station grill = new Station(UUID.randomUUID(), "Grill");
    madeAt(grill);
    given(printers.findAllByLocationId(LOCATION))
        .willReturn(List.of(claimed("Counter"), claimed("Bar")));

    assertThatThrownBy(() -> requests.reprintStation(LOCATION, ORDER, grill.id(), STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.NO_PRINTER_FOR_DOCUMENT));
    verifyNoInteractions(scheduler);
  }

  /** The order has one dish, which this station makes. */
  private void madeAt(Station station) {
    OrderView order = mock(OrderView.class);
    given(order.locationId()).willReturn(LOCATION);
    given(order.lines())
        .willReturn(
            List.of(
                new OrderView.Line(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "Burger",
                    1,
                    0,
                    BigDecimal.TEN,
                    BigDecimal.TEN,
                    List.of(),
                    "",
                    Optional.of(station),
                    Optional.empty(),
                    Optional.empty())));
    given(orders.find(ORDER)).willReturn(Optional.of(order));
  }

  private static Printer claimed(String name) {
    return TestPrinters.claimed(new Printer(LOCATION, name, name, PrinterRole.RECEIPT));
  }

  @Test
  void reprint_ofTestPageOrNoDocument_isValidationFailure() {
    for (PrintDocument document : new PrintDocument[] {PrintDocument.TEST_PAGE, null}) {
      assertThatThrownBy(() -> requests.reprint(LOCATION, ORDER, document, STAFF))
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED));
    }
  }

  @Test
  void testPrint_onUnclaimedPrinter_isRefused_andSchedulesNothing() {
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION))
        .willReturn(Optional.of(new Printer(LOCATION, "CPU1", "Kitchen", PrinterRole.KITCHEN)));

    assertThatThrownBy(() -> requests.testPrint(LOCATION, printerId, STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_NOT_CLAIMED));
    verifyNoInteractions(scheduler);
  }

  @Test
  @SuppressWarnings("unchecked")
  void testPrint_twiceInTheSameMillisecond_schedulesTwoTasks() {
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION))
        .willReturn(
            Optional.of(
                TestPrinters.claimed(
                    new Printer(LOCATION, "CPU1", "Kitchen", PrinterRole.KITCHEN))));

    requests.testPrint(LOCATION, printerId, STAFF);
    requests.testPrint(LOCATION, printerId, STAFF);

    ArgumentCaptor<SchedulableInstance<PrintTask>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(captor.capture());
    assertThat(captor.getAllValues())
        .extracting(SchedulableInstance::getId)
        .doesNotHaveDuplicates();
  }

  @Test
  void printClaimCode_schedulesTheClaimCodeTaskForThePrinter() {
    UUID printerId = UUID.randomUUID();

    requests.printClaimCode(LOCATION, printerId, STAFF);

    PrintTask task = scheduled("claim:%s:".formatted(printerId));
    assertThat(task.reason()).isEqualTo(PrintReason.CLAIM_CODE);
    assertThat(task.printerId()).isEqualTo(printerId);
    assertThat(task.requestedBy()).isEqualTo(STAFF);
  }

  @Test
  void testPrint_onPrinterAtTheLocation_schedulesTestPageAndAuditsIt() {
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION))
        .willReturn(
            Optional.of(
                TestPrinters.claimed(
                    new Printer(LOCATION, "CPU1", "Kitchen", PrinterRole.KITCHEN))));

    requests.testPrint(LOCATION, printerId, STAFF);

    PrintTask task = scheduled("test:%s:".formatted(printerId));
    assertThat(task.reason()).isEqualTo(PrintReason.TEST);
    assertThat(task.document()).isEqualTo(PrintDocument.TEST_PAGE);
    assertThat(task.printerId()).isEqualTo(printerId);
    verify(events)
        .publishEvent(
            new AuditEvent(
                "PRINTER_TEST_REQUESTED",
                AuditEvent.Outcome.SUCCESS,
                STAFF,
                "printer",
                printerId.toString()));
  }

  @Test
  void testPrint_onAnUnknownPrinter_isNotFound() {
    assertThatThrownBy(() -> requests.testPrint(LOCATION, UUID.randomUUID(), STAFF))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  private void printsAutomatically(AutoPrint when) {
    PrintOptions options =
        new PrintOptions(
            when,
            PrintOptions.DEFAULT.customerCopies(),
            PrintOptions.DEFAULT.kitchenCopies(),
            PrintOptions.DEFAULT.charset(),
            PrintOptions.DEFAULT.codeTable(),
            PrintOptions.DEFAULT.receipt());
    given(settings.current(LOCATION)).willReturn(options);
  }

  /**
   * The one task scheduled. A task asked for by a person ends in a random UUID, so two asked for in
   * the same millisecond are still two tasks (KAN-271).
   */
  @SuppressWarnings("unchecked")
  private PrintTask scheduled(String instanceIdPrefix) {
    ArgumentCaptor<SchedulableInstance<PrintTask>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(captor.capture());
    SchedulableInstance<PrintTask> instance = captor.getValue();
    if (instanceIdPrefix.endsWith(":")) {
      assertThat(instance.getId()).startsWith(instanceIdPrefix);
      assertThat(UUID.fromString(instance.getId().substring(instanceIdPrefix.length())))
          .isNotNull();
    } else {
      assertThat(instance.getId()).isEqualTo(instanceIdPrefix);
    }
    assertThat(instance.getNextExecutionTime(NOW)).isEqualTo(NOW);
    return instance.getTaskInstance().getData();
  }

  @Test
  void drawerUsed_opensItThroughThePrinterItIsPluggedInto() {
    UUID till = UUID.randomUUID();
    Printer waiting = new Printer(LOCATION, "waiting-1", "New", PrinterRole.RECEIPT);
    Printer counter =
        TestPrinters.claimed(new Printer(LOCATION, "counter-1", "Counter", PrinterRole.RECEIPT));
    ReflectionTestUtils.setField(counter, "id", UUID.randomUUID());
    given(printers.findAllByLocationIdAndDrawerDeviceId(LOCATION, till))
        .willReturn(List.of(waiting, counter));

    requests.onCashDrawerUsed(new CashDrawerUsed(LOCATION, UUID.randomUUID()));
    requests.onCashDrawerUsed(new CashDrawerUsed(LOCATION, till));

    PrintTask task = scheduled("open-drawer:");
    assertThat(task.reason()).isEqualTo(PrintReason.OPEN_DRAWER);
    assertThat(task.printerId()).isEqualTo(counter.getId());
    assertThat(task.requestedAt()).isEqualTo(NOW);
  }

  @Test
  void laterOrder_printsWhenTheKitchenHasToStartIt_howeverItWasTakenOn() {
    Instant kitchenAt = NOW.plusSeconds(7200);
    wantedLater(kitchenAt);
    printsAutomatically(AutoPrint.ON_PLACED);
    requests.onOrderPlaced(new OrderPlaced(ORDER, LOCATION, NOW, OrderChannel.WEBSITE));
    requests.onOrderPaid(new OrderPaid(ORDER, LOCATION));

    printsAutomatically(AutoPrint.ON_ACCEPTED);
    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CONFIRMED, NOW));

    ArgumentCaptor<SchedulableInstance<PrintTask>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(3)).scheduleIfNotExists(captor.capture());
    assertThat(captor.getAllValues())
        .allSatisfy(planned -> {
          assertThat(planned.getId()).isEqualTo("auto:%s".formatted(ORDER));
          assertThat(planned.getNextExecutionTime(NOW)).isEqualTo(kitchenAt);
          // A stale ticket is judged by its planned time, not by when the order came in (KAN-286).
          assertThat(planned.getTaskInstance().getData().requestedAt()).isEqualTo(kitchenAt);
        });
  }

  @Test
  void laterOrderTakenOnAfterItsKitchenTime_printsNow() {
    wantedLater(NOW.minusSeconds(60));
    printsAutomatically(AutoPrint.ON_ACCEPTED);

    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CONFIRMED, NOW));

    assertThat(scheduled("auto:%s".formatted(ORDER)).requestedAt()).isEqualTo(NOW);
  }

  @Test
  void laterOrderStartedEarlyOrMoved_movesItsPlannedTicket() {
    printsAutomatically(AutoPrint.ON_PLACED);
    // Starting it brings its kitchen time forward to now.
    wantedLater(NOW);
    requests.onOrderStatusChanged(
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.CONFIRMED, OrderStatus.PREPARING, NOW));
    verifyTicketMovedTo(NOW);

    Instant kitchenAt = NOW.plusSeconds(7200);
    wantedLater(kitchenAt);
    requests.onOrderTimeChanged(new OrderTimeChanged(ORDER, LOCATION, kitchenAt.plusSeconds(1800)));
    verifyTicketMovedTo(kitchenAt);

    // Only a ticket still planned moves; one that printed is not scheduled again.
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  private void verifyTicketMovedTo(Instant at) {
    ArgumentCaptor<PrintTask> task = ArgumentCaptor.forClass(PrintTask.class);
    verify(scheduler).tryReschedule(any(TaskInstanceId.class), eq(at), task.capture());
    assertThat(task.getValue().requestedAt()).isEqualTo(at);
    assertThat(task.getValue().orderId()).isEqualTo(ORDER);
  }

  /** Another till printed the order already; the ones of a marketplace print here. */
  @Test
  void orderFromOutside_printsUnlessAnotherTillDidSo() {
    printsAutomatically(AutoPrint.ON_ACCEPTED);
    OrderView order = mock(OrderView.class);
    given(orders.find(ORDER)).willReturn(Optional.of(order));
    OrderStatusChanged accepted =
        new OrderStatusChanged(ORDER, LOCATION, OrderStatus.PENDING, OrderStatus.CONFIRMED, NOW);

    given(order.source()).willReturn(from(OrderChannel.OTHER_TILL));
    requests.onOrderStatusChanged(accepted);
    verify(scheduler, never()).scheduleIfNotExists(any(SchedulableInstance.class));

    given(order.source()).willReturn(from(OrderChannel.DOORDASH));
    requests.onOrderStatusChanged(accepted);
    scheduled("auto:%s".formatted(ORDER));
  }

  private static OrderSource from(OrderChannel channel) {
    return OrderSource.external(
        channel, new OrderSource.ExternalOrder("dd-1", "4F2A"), UUID.randomUUID());
  }

  private void wantedLater(Instant kitchenAt) {
    OrderView order = mock(OrderView.class);
    given(order.source()).willReturn(OrderSource.WEBSITE);
    given(order.payment()).willReturn(OrderView.Payment.CASH_DUE);
    given(order.kitchenAt()).willReturn(Optional.of(kitchenAt));
    given(orders.find(ORDER)).willReturn(Optional.of(order));
  }
}

package dev.manish.dishpatch.printing.application;

import static dev.manish.dishpatch.printing.domain.PrintFrame.MAX_DOCUMENT_BYTES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.DaySalesReports;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.payment.DrawerReports;
import dev.manish.dishpatch.payment.GiftCardSlip;
import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.printing.OrderPrintFailed;
import dev.manish.dishpatch.printing.application.PrinterBrokers.Route;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.ReceiptFormats;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import dev.manish.dishpatch.printing.domain.TestPrinters;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class OrderPrinterTest {

  private static final PasswordEncoder CODES = new BCryptPasswordEncoder(4);

  private static final Instant NOW = Instant.parse("2026-12-20T01:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID STAFF = UUID.randomUUID();
  private static final String TASK_ID = "task-1";

  /** Broker settings: a printer silent for 90 seconds counts as offline. */
  private static final PrintingSettings PRINTING =
      new PrintingSettings(
          true,
          "localhost",
          1883,
          false,
          "worker",
          TestData.password(),
          "PrintSuccess",
          "heartbeat",
          Duration.ofSeconds(1),
          1,
          Duration.ofSeconds(90));

  private final OrderLookup orders = mock(OrderLookup.class);
  private final DrawerReports drawers = mock(DrawerReports.class);
  private final DaySalesReports daySales = mock(DaySalesReports.class);
  private final GiftCardSlips giftCards = mock(GiftCardSlips.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final PrintSettings settings = mock(PrintSettings.class);
  private final PrinterRepository printers = mock(PrinterRepository.class);
  private final PrinterStations stations = mock(PrinterStations.class);
  private final PrintJobRepository jobs = mock(PrintJobRepository.class);
  private final PrinterBrokers brokers = mock(PrinterBrokers.class);
  private final PrintJobs broker = mock(PrintJobs.class);
  private final Route onPlatform = new Route(broker, Optional.empty());
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final OrderPrinter printer =
      new OrderPrinter(
          orders,
          drawers,
          daySales,
          giftCards,
          locations,
          settings,
          printers,
          stations,
          jobs,
          brokers,
          PRINTING,
          Clock.fixed(NOW, ZoneOffset.UTC),
          mock(PlatformTransactionManager.class),
          CODES,
          new Branding("Heyord"),
          events);
  private final Printer kitchen =
      TestPrinters.claimed(new Printer(LOCATION, "kitchen-1", "Kitchen", PrinterRole.KITCHEN));
  private final Printer counter =
      TestPrinters.claimed(new Printer(LOCATION, "counter-1", "Counter", PrinterRole.RECEIPT));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
    SavedPrintJobs.giveIds(jobs);
    given(stations.of(any(), any())).willReturn(StationPrinters.NONE);
    ReflectionTestUtils.setField(kitchen, "id", UUID.randomUUID());
    ReflectionTestUtils.setField(counter, "id", UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void run_whenPrintingIsTurnedOff_printsNothing() {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.empty());
    given(locations.find(LOCATION)).willReturn(Optional.of(location("Suite 2")));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(jobs, never()).save(any());
  }

  @Test
  void run_whenTheLocationIsGone_printsNothing() {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.of(onPlatform));
    given(locations.find(LOCATION)).willReturn(Optional.empty());

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
  }

  @Test
  void run_automatic_printsEachDocumentOnItsOwnPrintersWithTheSettingsCopies() {
    ready(options(2, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, times(3)).print(anyString(), anyString(), any());
    List<PrintJob> saved = savedJobs(3);
    // The two printers print at the same time, so only each printer's own order is fixed.
    assertThat(saved)
        .extracting(job -> job.getPrinterName().orElseThrow(), PrintJob::getDocument)
        .containsExactlyInAnyOrder(
            tuple("Kitchen", PrintDocument.KITCHEN_TICKET),
            tuple("Kitchen", PrintDocument.KITCHEN_TICKET),
            tuple("Counter", PrintDocument.CUSTOMER_RECEIPT));
    assertThat(saved)
        .allSatisfy(job -> {
          assertThat(job.getReason()).isEqualTo(PrintReason.AUTOMATIC);
          assertThat(job.getOrderId()).contains(ORDER);
          assertThat(job.getRequestedBy()).isEmpty();
        });
  }

  @Test
  void run_scheduledOrder_printsThatTimeOnTheTicket() {
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    Instant later = NOW.plus(Duration.ofDays(1));
    given(orders.find(ORDER))
        .willReturn(Optional.of(order(0, OrderStatus.CONFIRMED, Optional.of(later))));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    ArgumentCaptor<byte[]> ticket = ArgumentCaptor.forClass(byte[].class);
    verify(broker).print(anyString(), anyString(), ticket.capture());
    ZoneId zone = location("Suite 2").timeZone();
    assertThat(new String(ticket.getValue(), StandardCharsets.ISO_8859_1))
        .contains(
            "READY BY %s, %s"
                .formatted(ReceiptFormats.date(later, zone), ReceiptFormats.time(later, zone)));
  }

  /** KAN-290: a customer who ordered signed in is named as a guest is. */
  @Test
  void run_signedInCustomer_printsTheNameTheOrderModuleGives() {
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    given(orders.customerName(any())).willReturn(Optional.of("Maya Chen"));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    ArgumentCaptor<byte[]> ticket = ArgumentCaptor.forClass(byte[].class);
    verify(broker).print(anyString(), anyString(), ticket.capture());
    assertThat(new String(ticket.getValue(), StandardCharsets.ISO_8859_1))
        .contains("For: Maya Chen");
  }

  @Test
  void run_automaticAgain_afterEveryCopyFinished_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, times(2)).print(anyString(), anyString(), any());
  }

  @Test
  void run_retriedAfterCrash_resendsOnlyTheUnfinishedCopy_underItsTicketId() {
    ready(options(3, 0), List.of(kitchen), PrintOutcome.PRINTED);
    given(broker.print(anyString(), anyString(), any()))
        .willReturn(PrintOutcome.PRINTED)
        .willThrow(new IllegalStateException("worker stopped"));

    assertThatThrownBy(() -> printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW)))
        .isInstanceOf(IllegalStateException.class);
    // The printer printed the cut-off copy before the worker stopped, so it discards it now.
    willReturn(PrintOutcome.DISCARDED, PrintOutcome.PRINTED)
        .given(broker)
        .print(anyString(), anyString(), any());
    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    ArgumentCaptor<String> tickets = ArgumentCaptor.forClass(String.class);
    verify(broker, times(4)).print(anyString(), tickets.capture(), any());
    List<String> sent = tickets.getAllValues();
    // Copy 1 is not sent again; copy 2 goes again under the same ticket id; copy 3 is new.
    assertThat(sent.get(2)).isEqualTo(sent.get(1));
    assertThat(List.of(sent.get(0), sent.get(1), sent.get(3))).doesNotHaveDuplicates();
    assertThat(savedJobs(3))
        .extracting(job -> job.getOutcome().orElseThrow())
        .containsExactly(PrintOutcome.PRINTED, PrintOutcome.PRINTED, PrintOutcome.PRINTED);
  }

  @Test
  void run_orderTooLongForOneJob_printsItInParts_asOneRecordedCopy() {
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(400)));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    ArgumentCaptor<String> tickets = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<byte[]> parts = ArgumentCaptor.forClass(byte[].class);
    verify(broker, atLeast(2)).print(anyString(), tickets.capture(), parts.capture());
    assertThat(parts.getAllValues())
        .allSatisfy(part -> assertThat(part.length).isLessThanOrEqualTo(MAX_DOCUMENT_BYTES));
    PrintJob job = savedJobs(1).getFirst();
    assertThat(tickets.getAllValues())
        .allSatisfy(ticket -> assertThat(ticket).startsWith(job.getId() + "-"));
    assertThat(job.getOutcome()).contains(PrintOutcome.PRINTED);
    String printed =
        parts.getAllValues().stream()
            .map(part -> new String(part, StandardCharsets.ISO_8859_1))
            .reduce("", String::concat);
    assertThat(printed).contains("1x ITEM 1 WITH", "1x ITEM 400 WITH");
  }

  @Test
  void run_automatic_whenTheOrderIsGone_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.empty());

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
  }

  @Test
  void run_automatic_withEveryDocumentTurnedOff_printsNothing() {
    ready(options(0, 0), List.of(counter), PrintOutcome.PRINTED);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
  }

  @Test
  void run_reprint_printsOneCopy_onTheOnlyPrinterWhateverItsRole() {
    ready(options(0, 3), List.of(kitchen), PrintOutcome.TIMED_OUT);

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getPrinterName()).contains("Kitchen");
    assertThat(job.getDocument()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
    assertThat(job.getReason()).isEqualTo(PrintReason.REPRINT);
    assertThat(job.getRequestedBy()).contains(STAFF);
    assertThat(job.getOutcome()).contains(PrintOutcome.TIMED_OUT);
  }

  /**
   * KAN-290: a receipt names the customer and the address, so it never comes out in the kitchen.
   */
  @Test
  void run_withNoPrinterForTheReceipt_printsTheTicketOnly_andRecordsTheReceiptOnce() {
    Printer secondKitchen =
        TestPrinters.claimed(new Printer(LOCATION, "kitchen-2", "Grill", PrinterRole.KITCHEN));
    ReflectionTestUtils.setField(secondKitchen, "id", UUID.randomUUID());
    ready(options(1, 2), List.of(kitchen, secondKitchen), PrintOutcome.PRINTED);
    PrintTask task = PrintTask.automatic(LOCATION, ORDER, NOW);

    printer.run(TASK_ID, task);
    printer.run(TASK_ID, task);

    ArgumentCaptor<byte[]> printed = ArgumentCaptor.forClass(byte[].class);
    verify(broker, times(2)).print(anyString(), anyString(), printed.capture());
    assertThat(printed.getAllValues())
        .allSatisfy(ticket ->
            assertThat(new String(ticket, StandardCharsets.ISO_8859_1)).contains("KITCHEN"));
    assertThat(savedJobs(3))
        .filteredOn(job -> job.getPrinterId().isEmpty())
        .singleElement()
        .satisfies(job -> {
          assertThat(job.getDocument()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
          assertThat(job.getOutcome()).contains(PrintOutcome.NOT_RECEIVED);
          assertThat(job.getOrderId()).contains(ORDER);
          assertThat(job.getPrinterName()).isEmpty();
        });
  }

  @Test
  void run_atLocationWithoutPrinters_printsAndRecordsNothing() {
    ready(options(1, 1), List.of(), PrintOutcome.PRINTED);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_reprint_receiptCarriesTheStoreAndTheOrder() {
    ready(options(0, 1), List.of(counter), PrintOutcome.PRINTED);
    given(locations.find(LOCATION)).willReturn(Optional.of(location("")));
    given(orders.paymentMethod(any())).willReturn(Optional.of("card at till"));

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    assertThat(printedText())
        .contains("T H A I   G A R D E N", "12 Main St", "Springfield, IL 62704", "DT-1042")
        .contains("PAYMENT       : Card");
  }

  @Test
  void run_testPage_printsOnlyOnTheChosenPrinter() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(counter));

    printer.run(TASK_ID, PrintTask.test(LOCATION, printerId, STAFF, NOW));

    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getDocument()).isEqualTo(PrintDocument.TEST_PAGE);
    assertThat(job.getOrderId()).isEmpty();
    assertThat(job.getPrinterName()).contains("Counter");
    assertThat(printedText()).containsIgnoringCase("Thai Garden").containsIgnoringCase("Counter");
  }

  @Test
  void run_testPage_forRemovedPrinter_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.empty());

    printer.run(TASK_ID, PrintTask.test(LOCATION, printerId, STAFF, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
  }

  @Test
  void run_testPage_onUnclaimedPrinter_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    Printer unclaimed = new Printer(LOCATION, "new-1", "New", PrinterRole.RECEIPT);
    given(printers.findByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(unclaimed));

    printer.run(TASK_ID, PrintTask.test(LOCATION, printerId, STAFF, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
  }

  @Test
  void run_claimCode_printsTheCodeThatClaimsThePrinter_andRecordsNoJob() {
    ready(options(1, 1), List.of(), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    Printer unclaimed = new Printer(LOCATION, "new-1", "New", PrinterRole.RECEIPT);
    given(printers.lockByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(unclaimed));

    printer.run(TASK_ID, PrintTask.claimCode(LOCATION, printerId, STAFF, NOW));

    verify(broker).print(eq("Prnnew-1"), anyString(), any());
    verify(printers).saveAndFlush(unclaimed);
    verify(jobs, never()).save(any());
    String printed = printedText();
    assertThat(printed)
        .contains("adding this printer in Heyord")
        .doesNotContainIgnoringCase("Thai Garden");
    Matcher code = Pattern.compile("\\b[0-9]{8}\\b").matcher(printed);
    assertThat(code.find()).isTrue();
    String printedCode = code.group();
    assertThat(
            unclaimed.claim(
                hash -> CODES.matches(printedCode, hash), NOW.plus(Duration.ofMinutes(14))))
        .isTrue();
  }

  @Test
  void run_claimCode_whenTheLocationSwitchedBrokersMeanwhile_printsNothingAndSavesNoCode() {
    ready(options(1, 1), List.of(), PrintOutcome.PRINTED);
    given(brokers.stillUses(LOCATION, onPlatform)).willReturn(false);

    printer.run(TASK_ID, PrintTask.claimCode(LOCATION, UUID.randomUUID(), STAFF, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(printers, never()).saveAndFlush(any());
  }

  @Test
  void run_claimCode_onClaimedPrinter_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    given(printers.lockByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(counter));

    printer.run(TASK_ID, PrintTask.claimCode(LOCATION, printerId, STAFF, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(printers, never()).saveAndFlush(any());
  }

  @Test
  void run_automatic_afterWaitingTooLong_recordsEveryCopyAsExpired_andSendsNothing() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    Instant asked = NOW.minus(OrderPrinter.ORDER_TASK_MAX_AGE).minusSeconds(1);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, asked));

    verify(broker, never()).print(anyString(), anyString(), any());
    assertThat(savedJobs(2))
        .extracting(job -> job.getOutcome().orElseThrow())
        .containsOnly(PrintOutcome.EXPIRED);
  }

  @Test
  void run_automatic_justInsideTheLimit_stillPrints() {
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    Instant asked = NOW.minus(OrderPrinter.ORDER_TASK_MAX_AGE);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, asked));

    assertThat(savedJobs(1).getFirst().getOutcome()).contains(PrintOutcome.PRINTED);
  }

  @Test
  void run_expiredTask_retried_keepsTheCopiesAlreadyRecorded() {
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));
    Instant asked = NOW.minus(OrderPrinter.ORDER_TASK_MAX_AGE).minusSeconds(1);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, asked));

    assertThat(savedJobs(1).getFirst().getOutcome()).contains(PrintOutcome.PRINTED);
  }

  @Test
  void run_testPage_afterFiveMinutes_isRecordedAsExpired() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(counter));
    Instant asked = NOW.minus(OrderPrinter.PRINTER_TASK_MAX_AGE).minusSeconds(1);

    printer.run(TASK_ID, PrintTask.test(LOCATION, printerId, STAFF, asked));

    verify(broker, never()).print(anyString(), anyString(), any());
    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getDocument()).isEqualTo(PrintDocument.TEST_PAGE);
    assertThat(job.getOutcome()).contains(PrintOutcome.EXPIRED);
  }

  @Test
  void run_claimCode_afterFiveMinutes_printsNothingAndSavesNoCode() {
    ready(options(1, 1), List.of(), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    Instant asked = NOW.minus(OrderPrinter.PRINTER_TASK_MAX_AGE).minusSeconds(1);

    printer.run(TASK_ID, PrintTask.claimCode(LOCATION, printerId, STAFF, asked));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(printers, never()).lockByIdAndLocationId(any(), any());
    verify(jobs, never()).save(any());
  }

  /** KAN-377: ESC p, and nothing on paper or in the history. */
  @Test
  void run_openDrawer_sendsThePulseOnce_whileSomeoneWaits() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(printers.findByIdAndLocationId(counter.getId(), LOCATION))
        .willReturn(Optional.of(counter));

    printer.run(TASK_ID, PrintTask.openDrawer(LOCATION, counter.getId(), NOW));
    Instant tooLongAgo = NOW.minus(OrderPrinter.DRAWER_TASK_MAX_AGE).minusSeconds(1);
    printer.run("task-2", PrintTask.openDrawer(LOCATION, counter.getId(), tooLongAgo));

    ArgumentCaptor<byte[]> sent = ArgumentCaptor.forClass(byte[].class);
    verify(broker).print(eq(counter.commandTopic()), eq(TASK_ID), sent.capture());
    assertThat(sent.getValue()).containsExactly(0x1b, 'p', 0, 25, 250);
    verify(jobs, never()).save(any());
  }

  @Test
  void run_drawerReport_printsOnTheReceiptPrinter_withoutAnOrder() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    DrawerReport report = DrawerReportPageTest.closed();
    given(drawers.of(report.id())).willReturn(report);

    printer.run(TASK_ID, PrintTask.drawerReport(LOCATION, report.id(), STAFF, NOW));

    assertThat(printedText()).contains("CASH DRAWER", "Difference");
    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getPrinterName()).contains("Counter");
    assertThat(job.getDocument()).isEqualTo(PrintDocument.DRAWER_REPORT);
    assertThat(job.getOrderId()).isEmpty();
  }

  @Test
  void run_daySales_printsOnTheReceiptPrinter_withoutAnOrder() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    LocalDate day = LocalDate.of(2027, 1, 2);
    given(daySales.of(LOCATION, Optional.of(day), Optional.empty()))
        .willReturn(DaySalesPageTest.day());

    printer.run(TASK_ID, PrintTask.daySales(LOCATION, day, null, STAFF, NOW));

    assertThat(printedText()).contains("SALES", "12 x Momo");
    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getPrinterName()).contains("Counter");
    assertThat(job.getDocument()).isEqualTo(PrintDocument.DAY_SALES);
    assertThat(job.getOrderId()).isEmpty();
  }

  @Test
  void run_giftCard_printsItsSlipOnTheReceiptPrinter() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    UUID card = UUID.randomUUID();
    given(giftCards.of(card))
        .willReturn(
            new GiftCardSlip("7KQ2-M4XP-9TRB-C6WN", Money.of("50.00", "USD"), Optional.of("Mom")));

    printer.run(TASK_ID, PrintTask.giftCard(LOCATION, card, UUID.randomUUID(), NOW));

    assertThat(printedText())
        .contains("GIFT CARD", "$50.00", "For Mom", "7KQ2-M4XP-9TRB-C6WN", "never expires");
    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getPrinterName()).contains("Counter");
    assertThat(job.getDocument()).isEqualTo(PrintDocument.GIFT_CARD);
  }

  @Test
  void run_taskStoredWithoutRequestTime_stillPrints() {
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    PrintTask stored =
        new PrintTask(
            PrintReason.AUTOMATIC, LOCATION, ORDER, null, null, null, UUID.randomUUID(), "", null);

    printer.run(TASK_ID, stored);

    assertThat(savedJobs(1).getFirst().getOutcome()).contains(PrintOutcome.PRINTED);
  }

  @Test
  void run_automatic_forOrderCancelledWhileWaiting_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(0, OrderStatus.CANCELLED)));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_reprint_forFinishedOrder_stillPrints() {
    ready(options(0, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(0, OrderStatus.DELIVERED)));

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    assertThat(savedJobs(1).getFirst().getOutcome()).contains(PrintOutcome.PRINTED);
  }

  @Test
  void run_onePrinter_getsTheKitchenTicketBeforeTheReceipt() {
    ready(options(2, 1), List.of(counter), PrintOutcome.PRINTED);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    assertThat(savedJobs(3))
        .extracting(PrintJob::getDocument)
        .containsExactly(
            PrintDocument.KITCHEN_TICKET,
            PrintDocument.KITCHEN_TICKET,
            PrintDocument.CUSTOMER_RECEIPT);
  }

  @Test
  void run_withCopiesThatDidNotPrint_tellsSoOnce_butOnlyAboutOrders() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.NOT_RECEIVED);
    given(jobs.existsByTaskIdAndOutcomeIn(eq(TASK_ID), any())).willReturn(true);

    printer.run(TASK_ID, PrintTask.test(LOCATION, kitchen.getId(), UUID.randomUUID(), NOW));
    verify(events, never()).publishEvent(any(Object.class));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));
    verify(events).publishEvent(new OrderPrintFailed(ORDER, LOCATION));
  }

  @Test
  void run_printerKnownToBeOffline_isRecordedNotReceived_withoutWaitingOnIt() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    ReflectionTestUtils.setField(kitchen, "lastSeenAt", NOW.minus(Duration.ofMinutes(10)));
    ReflectionTestUtils.setField(counter, "lastSeenAt", NOW.minusSeconds(10));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(eq(kitchen.commandTopic()), anyString(), any());
    verify(broker).print(eq(counter.commandTopic()), anyString(), any());
    assertThat(savedJobs(2))
        .extracting(
            job -> job.getPrinterName().orElseThrow(), job -> job.getOutcome().orElseThrow())
        .containsExactlyInAnyOrder(
            tuple("Kitchen", PrintOutcome.NOT_RECEIVED), tuple("Counter", PrintOutcome.PRINTED));
  }

  /** KAN-389: each station's printer prints its own part, and expo's prints the whole order. */
  @Test
  void run_orderMadeAtTwoStations_printsAnotherTicketOnEachPrinter() {
    Station grill = station("Grill");
    Station fryer = station("Fryer");
    Printer grills = kitchenPrinter("Grill printer");
    Printer fryers = kitchenPrinter("Fryer printer");
    ready(options(1, 1), List.of(grills, fryers, kitchen, counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER))
        .willReturn(Optional.of(order(line("Burger", grill), line("Fries", fryer))));
    printFor(Map.of(grills, grill, fryers, fryer));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    assertThat(printedBy(grills)).contains("GRILL", "BURGER", "DT-1042").doesNotContain("FRIES");
    assertThat(printedBy(fryers)).contains("FRYER", "FRIES", "DT-1042").doesNotContain("BURGER");
    assertThat(printedBy(kitchen)).contains("BURGER", "FRIES").doesNotContain("GRILL", "FRYER");
    assertThat(printedBy(counter)).contains("Burger", "Fries").doesNotContain("*** KITCHEN ***");
    assertThat(savedJobs(4))
        .extracting(
            job -> job.getPrinterName().orElseThrow(),
            PrintJob::getDocument,
            PrintJob::getStationNames)
        .containsExactlyInAnyOrder(
            tuple("Grill printer", PrintDocument.KITCHEN_TICKET, Optional.of("Grill")),
            tuple("Fryer printer", PrintDocument.KITCHEN_TICKET, Optional.of("Fryer")),
            tuple("Kitchen", PrintDocument.KITCHEN_TICKET, Optional.empty()),
            tuple("Counter", PrintDocument.CUSTOMER_RECEIPT, Optional.empty()));
  }

  /** The location has stations, but no printer is for one: the same bytes as without stations. */
  @Test
  void run_stationsWithoutAssignedPrinters_printsExactlyAsWithoutStations() {
    Station grill = station("Grill");
    OrderView plain = order();
    OrderView.Line line = plain.lines().getFirst();
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));
    given(orders.find(ORDER)).willReturn(Optional.of(order(line(line.itemName(), grill))));
    given(stations.of(any(), any())).willReturn(new StationPrinters(Set.of(grill.id()), Map.of()));

    printer.run("task-2", PrintTask.automatic(LOCATION, ORDER, NOW));

    ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
    verify(broker, times(2)).print(eq(kitchen.commandTopic()), anyString(), bytes.capture());
    assertThat(bytes.getAllValues().get(1)).isEqualTo(bytes.getAllValues().get(0));
  }

  /**
   * No printer has the fryer, so its dish is on the grill's ticket, under a heading that says so.
   */
  @Test
  void run_stationWithoutPrinter_printsItsDishesOnTheOtherTickets_alsoWhenReprinted() {
    Station grill = station("Grill");
    Station fryer = station("Fryer");
    ready(options(1, 0), List.of(kitchen), PrintOutcome.PRINTED);
    given(orders.find(ORDER))
        .willReturn(Optional.of(order(line("Burger", grill), line("Fries", fryer))));
    given(stations.of(any(), any()))
        .willReturn(
            new StationPrinters(
                Set.of(grill.id(), fryer.id()), Map.of(kitchen.getId(), List.of(grill.id()))));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));
    printer.run("task-2", PrintTask.reprintStation(LOCATION, ORDER, fryer.id(), STAFF, NOW));

    ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
    verify(broker, times(2)).print(eq(kitchen.commandTopic()), anyString(), bytes.capture());
    assertThat(text(bytes.getAllValues().get(0)))
        .containsSubsequence("BURGER", "NO PRINTER: FRYER", "FRIES");
    assertThat(text(bytes.getAllValues().get(1)))
        .contains("NO PRINTER: FRYER", "FRIES")
        .doesNotContain("BURGER");
    assertThat(savedJobs(2))
        .extracting(PrintJob::getStationNames, job -> job.getOutcome().orElseThrow())
        .containsExactly(
            tuple(Optional.of("Grill, Fryer"), PrintOutcome.PRINTED),
            tuple(Optional.of("Fryer"), PrintOutcome.PRINTED));
  }

  /** Staff took the fryer's only dish off, and added something that isn't on the menu. */
  @Test
  void run_orderChangedByStaff_tellsEachStationWhatIsOff() {
    Station grill = station("Grill");
    Station fryer = station("Fryer");
    Printer grills = kitchenPrinter("Grill printer");
    Printer fryers = kitchenPrinter("Fryer printer");
    ready(options(1, 1), List.of(grills, fryers), PrintOutcome.PRINTED);
    OrderView.Line custom =
        new OrderView.Line(
            UUID.randomUUID(),
            null,
            "Party platter",
            1,
            0,
            BigDecimal.TEN,
            BigDecimal.TEN,
            List.of(),
            "",
            Optional.empty(),
            Optional.of(new OrderView.LineChange(OrderView.LineChange.Kind.ADDED, null)));
    given(orders.find(ORDER))
        .willReturn(
            Optional.of(
                order(
                    OrderStatus.PREPARING,
                    Optional.empty(),
                    List.of(line("Burger", grill), custom),
                    List.of(line("Fries", fryer)))));
    printFor(Map.of(grills, grill, fryers, fryer));

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.KITCHEN_TICKET, STAFF, NOW));

    assertThat(printedBy(grills))
        .containsSubsequence("GRILL", "ORDER CHANGED", "BURGER", "NO STATION:", "ADDED", "PARTY")
        .doesNotContain("DO NOT MAKE", "FRIES");
    assertThat(printedBy(fryers))
        .containsSubsequence("FRYER", "ORDER CHANGED", "PARTY", "DO NOT MAKE:", "FRIES")
        .doesNotContain("BURGER");
  }

  @Test
  void run_reprintOfOneStation_printsItsPartOnItsPrinterAlone() {
    Station grill = station("Grill");
    Station fryer = station("Fryer");
    Printer grills = kitchenPrinter("Grill printer");
    Printer fryers = kitchenPrinter("Fryer printer");
    ready(options(3, 3), List.of(grills, fryers, kitchen, counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER))
        .willReturn(Optional.of(order(line("Burger", grill), line("Fries", fryer))));
    printFor(Map.of(grills, grill, fryers, fryer));

    printer.run(TASK_ID, PrintTask.reprintStation(LOCATION, ORDER, fryer.id(), STAFF, NOW));

    assertThat(printedBy(fryers)).contains("FRIES").doesNotContain("BURGER");
    assertThat(savedJobs(1).getFirst().getRequestedBy()).contains(STAFF);
  }

  @Test
  void run_reprintOfStationWithNothingLeftToMake_printsNothing() {
    Station grill = station("Grill");
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(line("Burger", grill))));

    printer.run(TASK_ID, PrintTask.reprintStation(LOCATION, ORDER, UUID.randomUUID(), STAFF, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_slowPrinter_doesNotHoldUpAnotherPrinter() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    CountDownLatch counterPrinted = new CountDownLatch(1);
    // The kitchen printer answers only once the counter printer has printed. Sent one after the
    // other, kitchen first, the kitchen send would wait out this bound and time out; sent at the
    // same time, it returns as soon as the counter's send starts.
    given(broker.print(eq(kitchen.commandTopic()), anyString(), any()))
        .willAnswer(call ->
            counterPrinted.await(30, TimeUnit.SECONDS)
                ? PrintOutcome.PRINTED
                : PrintOutcome.TIMED_OUT);
    given(broker.print(eq(counter.commandTopic()), anyString(), any()))
        .willAnswer(call -> {
          counterPrinted.countDown();
          return PrintOutcome.PRINTED;
        });

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    assertThat(savedJobs(2))
        .extracting(job -> job.getOutcome().orElseThrow())
        .containsOnly(PrintOutcome.PRINTED);
  }

  @Test
  void run_eachPrinterThread_carriesTheTasksTenant() {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    UUID bound = TenantContext.require();
    List<Optional<UUID>> seen = new CopyOnWriteArrayList<>();
    given(broker.print(anyString(), anyString(), any()))
        .willAnswer(call -> {
          seen.add(TenantContext.current());
          return PrintOutcome.PRINTED;
        });

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    assertThat(seen).hasSize(2).containsOnly(Optional.of(bound));
  }

  /** KAN-507: the other printer's copy goes out, and the rest waits without holding the thread. */
  @Test
  void run_whenOnePrinterOwesAnAnswer_printsTheOtherCopies_andTheRestAtTheNextRun() {
    ready(options(2, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    given(broker.print(eq(kitchen.commandTopic()), anyString(), any()))
        .willThrow(new PrinterUnansweredException(kitchen.commandTopic()));
    given(jobs.existsByTaskIdAndOutcomeIn(any(), any())).willReturn(true);

    assertThat(printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW))).isFalse();

    verify(broker).print(eq(kitchen.commandTopic()), anyString(), any());
    verify(broker).print(eq(counter.commandTopic()), anyString(), any());
    verify(events, never()).publishEvent(any(Object.class));

    willReturn(PrintOutcome.PRINTED)
        .given(broker)
        .print(eq(kitchen.commandTopic()), anyString(), any());

    assertThat(printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW))).isTrue();

    verify(broker, times(3)).print(eq(kitchen.commandTopic()), anyString(), any());
    verify(broker).print(eq(counter.commandTopic()), anyString(), any());
    assertThat(savedJobs(3))
        .extracting(job -> job.getOutcome().orElseThrow())
        .containsOnly(PrintOutcome.PRINTED);
    verify(events).publishEvent(any(OrderPrintFailed.class));
  }

  @Test
  void run_interruptedWhileSending_failsTheTask_andLeavesTheCopyForTheRetry() throws Exception {
    ready(options(1, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);
    CountDownLatch sending = new CountDownLatch(2);
    // Waits until interrupted, then returns with the flag set, as the real broker's wait does.
    given(broker.print(anyString(), anyString(), any()))
        .willAnswer(call -> {
          sending.countDown();
          try {
            new CountDownLatch(1).await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return PrintOutcome.NOT_RECEIVED;
        });
    UUID tenantId = TenantContext.require();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread run =
        Thread.ofVirtual()
            .start(() -> {
              try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
                printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));
              } catch (RuntimeException e) {
                failure.set(e);
              }
            });
    // Generous bounds: they only stop a broken build from hanging, never time a correct one.
    assertThat(sending.await(30, TimeUnit.SECONDS)).isTrue();

    run.interrupt();
    run.join(Duration.ofSeconds(30));

    assertThat(run.isAlive()).isFalse();
    assertThat(failure.get())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("interrupted");
    assertThat(SavedPrintJobs.saved(jobs)).noneMatch(PrintJob::isFinished);
  }

  private void ready(PrintOptions options, List<Printer> available, PrintOutcome outcome) {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.of(onPlatform));
    given(brokers.stillUses(LOCATION, onPlatform)).willReturn(true);
    given(locations.find(LOCATION)).willReturn(Optional.of(location("Suite 2")));
    given(settings.current(LOCATION)).willReturn(options);
    given(printers.findAllByLocationId(LOCATION)).willReturn(available);
    given(orders.find(ORDER)).willReturn(Optional.of(order()));
    given(broker.print(anyString(), anyString(), any())).willReturn(outcome);
  }

  private List<PrintJob> savedJobs(int count) {
    List<PrintJob> saved = SavedPrintJobs.saved(jobs);
    assertThat(saved).hasSize(count).allSatisfy(job -> assertThat(job.isFinished()).isTrue());
    return saved;
  }

  private static Station station(String name) {
    return new Station(UUID.randomUUID(), name);
  }

  private static Printer kitchenPrinter(String name) {
    Printer added =
        TestPrinters.claimed(
            new Printer(LOCATION, name.replace(' ', '-'), name, PrinterRole.KITCHEN));
    ReflectionTestUtils.setField(added, "id", UUID.randomUUID());
    return added;
  }

  /** Assigns one station to each of these printers. */
  private void printFor(Map<Printer, Station> assigned) {
    given(stations.of(any(), any()))
        .willReturn(
            new StationPrinters(
                assigned.values().stream().map(Station::id).collect(Collectors.toSet()),
                assigned.entrySet().stream()
                    .collect(
                        Collectors.toMap(
                            entry -> entry.getKey().getId(),
                            entry -> List.of(entry.getValue().id())))));
  }

  private String printedBy(Printer on) {
    ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
    verify(broker).print(eq(on.commandTopic()), anyString(), bytes.capture());
    return text(bytes.getValue());
  }

  private static String text(byte[] printed) {
    return new String(printed, StandardCharsets.ISO_8859_1);
  }

  private String printedText() {
    ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
    verify(broker).print(anyString(), anyString(), bytes.capture());
    return new String(bytes.getValue(), StandardCharsets.ISO_8859_1);
  }

  private static PrintOptions options(int kitchenCopies, int customerCopies) {
    PrintOptions defaults = PrintOptions.DEFAULT;
    return new PrintOptions(
        AutoPrint.ON_PLACED,
        customerCopies,
        kitchenCopies,
        defaults.charset(),
        defaults.codeTable(),
        defaults.receipt());
  }

  private static LocationProfiles.LocationProfile location(String line2) {
    return new LocationProfiles.LocationProfile(
        LOCATION,
        "Thai Garden",
        new LocationProfiles.Address("12 Main St", line2, "Springfield", "IL", "62704", "US"),
        "+12175550100",
        ZoneId.of("America/Chicago"),
        Currency.getInstance("USD"),
        true);
  }

  private static OrderView.Line line(String item, Station station) {
    return new OrderView.Line(
        UUID.randomUUID(),
        UUID.randomUUID(),
        item,
        1,
        0,
        new BigDecimal("13.50"),
        new BigDecimal("13.50"),
        List.of(),
        "",
        Optional.of(station),
        Optional.empty());
  }

  private static OrderView order() {
    return order(0);
  }

  private static OrderView order(int extraItems) {
    return order(extraItems, OrderStatus.CONFIRMED);
  }

  /** The order, with this many extra items on it, for orders too long for one print job. */
  private static OrderView order(int extraItems, OrderStatus status) {
    return order(extraItems, status, Optional.empty());
  }

  private static OrderView order(
      int extraItems, OrderStatus status, Optional<Instant> requestedTime) {
    List<OrderView.Line> lines = new ArrayList<>();
    lines.add(
        new OrderView.Line(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Pad Thai",
            1,
            0,
            new BigDecimal("13.50"),
            new BigDecimal("13.50"),
            List.of(),
            ""));
    for (int item = 1; item <= extraItems; item++) {
      lines.add(
          new OrderView.Line(
              UUID.randomUUID(),
              UUID.randomUUID(),
              "Item %d with a long name for the ticket".formatted(item),
              1,
              0,
              new BigDecimal("1.00"),
              new BigDecimal("1.00"),
              List.of(),
              ""));
    }
    return order(status, requestedTime, lines);
  }

  private static OrderView order(OrderView.Line... lines) {
    return order(OrderStatus.CONFIRMED, Optional.empty(), List.of(lines));
  }

  private static OrderView order(
      OrderStatus status, Optional<Instant> requestedTime, List<OrderView.Line> lines) {
    return order(status, requestedTime, lines, List.of());
  }

  private static OrderView order(
      OrderStatus status,
      Optional<Instant> requestedTime,
      List<OrderView.Line> lines,
      List<OrderView.Line> removed) {
    return new OrderView(
        ORDER,
        LOCATION,
        "DT-1042",
        status,
        NOW,
        requestedTime,
        Optional.empty(),
        false,
        Optional.empty(),
        Optional.of(new OrderView.Guest("Ana Silva", "ana@example.com", "+12175550123")),
        Optional.empty(),
        List.copyOf(lines),
        new OrderView.Totals(
            money("13.50"),
            money("0.00"),
            money("1.35"),
            money("0.00"),
            money("0.00"),
            money("0.00"),
            money("0.00"),
            money("0.00"),
            money("14.85"),
            money("0.00")),
        OrderView.Payment.PAID,
        "",
        OrderSource.WEBSITE,
        Fulfillment.PICKUP,
        Optional.empty(),
        removed.isEmpty() ? Optional.empty() : Optional.of(new OrderView.LastChange(NOW, removed)));
  }

  private static Money money(String amount) {
    return Money.of(amount, "USD");
  }
}

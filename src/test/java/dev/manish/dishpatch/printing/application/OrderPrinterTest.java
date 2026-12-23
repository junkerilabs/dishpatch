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
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.TestPrinters;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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

  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final PrintSettings settings = mock(PrintSettings.class);
  private final PrinterRepository printers = mock(PrinterRepository.class);
  private final PrintJobRepository jobs = mock(PrintJobRepository.class);
  private final PrinterBrokers brokers = mock(PrinterBrokers.class);
  private final PrintJobs broker = mock(PrintJobs.class);
  private final OrderPrinter printer =
      new OrderPrinter(
          orders,
          locations,
          settings,
          printers,
          jobs,
          brokers,
          new PrintingSettings(
              true,
              "localhost",
              8883,
              true,
              "worker",
              dev.manish.dishpatch.support.TestData.password(),
              "PrintSuccess",
              "heartbeat",
              Duration.ofSeconds(15),
              3,
              Duration.ofSeconds(90)),
          Clock.fixed(NOW, ZoneOffset.UTC),
          mock(PlatformTransactionManager.class),
          CODES);
  private final Printer kitchen =
      TestPrinters.claimed(new Printer(LOCATION, "kitchen-1", "Kitchen", PrinterRole.KITCHEN));
  private final Printer counter =
      TestPrinters.claimed(new Printer(LOCATION, "counter-1", "Counter", PrinterRole.RECEIPT));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
    SavedPrintJobs.giveIds(jobs);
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
    given(brokers.forLocation(LOCATION)).willReturn(Optional.of(broker));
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
    assertThat(saved)
        .extracting(PrintJob::getPrinterName, PrintJob::getDocument)
        .containsExactly(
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
  void run_reprint_printsOneCopyAndUsesAnyPrinterWhenNoneHasTheRole() {
    ready(options(0, 3), List.of(kitchen), PrintOutcome.TIMED_OUT);

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getPrinterName()).isEqualTo("Kitchen");
    assertThat(job.getDocument()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
    assertThat(job.getReason()).isEqualTo(PrintReason.REPRINT);
    assertThat(job.getRequestedBy()).contains(STAFF);
    assertThat(job.getOutcome()).contains(PrintOutcome.TIMED_OUT);
  }

  @Test
  void run_reprint_receiptCarriesTheStoreAndTheOrder() {
    ready(options(0, 1), List.of(counter), PrintOutcome.PRINTED);
    given(locations.find(LOCATION)).willReturn(Optional.of(location("")));

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    String printed = printedText();
    assertThat(printed)
        .containsIgnoringCase("Thai Garden")
        .contains("12 Main St, Springfield, IL 62704", "DT-1042");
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
    assertThat(job.getPrinterName()).isEqualTo("Counter");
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
    assertThat(printed).doesNotContainIgnoringCase("Thai Garden");
    Matcher code = Pattern.compile("\\b[0-9]{8}\\b").matcher(printed);
    assertThat(code.find()).isTrue();
    String printedCode = code.group();
    assertThat(
            unclaimed.claim(
                hash -> CODES.matches(printedCode, hash), NOW.plus(Duration.ofMinutes(14))))
        .isTrue();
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
  void run_automatic_whenTheTaskIsStale_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW.minus(Duration.ofMinutes(31))));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_testPage_whenTheTaskIsStale_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(counter));

    printer.run(
        TASK_ID, PrintTask.test(LOCATION, printerId, STAFF, NOW.minus(Duration.ofMinutes(6))));

    verify(broker, never()).print(anyString(), anyString(), any());
  }

  @Test
  void run_automatic_whenTheOrderWasCancelled_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(OrderStatus.CANCELLED)));

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_reprint_whenTheOrderWasCancelled_stillPrints() {
    ready(options(0, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(OrderStatus.CANCELLED)));

    printer.run(
        TASK_ID, PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    verify(broker, times(1)).print(anyString(), anyString(), any());
  }

  @Test
  void run_whenKnownPrinterIsOffline_recordsNotReceivedWithoutSending() {
    Printer offline = mock(Printer.class);
    given(offline.getRole()).willReturn(PrinterRole.RECEIPT);
    given(offline.getLocationId()).willReturn(LOCATION);
    given(offline.getId()).willReturn(UUID.randomUUID());
    given(offline.getName()).willReturn("Counter");
    given(offline.getLastSeenAt()).willReturn(Optional.of(NOW.minus(Duration.ofHours(1))));
    given(offline.isOnline(NOW, Duration.ofSeconds(90))).willReturn(false);
    ready(options(0, 1), List.of(offline), PrintOutcome.PRINTED);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), anyString(), any());
    assertThat(savedJobs(1).getFirst().getOutcome()).contains(PrintOutcome.NOT_RECEIVED);
  }

  private void ready(PrintOptions options, List<Printer> available, PrintOutcome outcome) {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.of(broker));
    given(locations.find(LOCATION)).willReturn(Optional.of(location("Suite 2")));
    given(settings.current(LOCATION)).willReturn(options);
    given(printers.findAllByLocationIdAndClaimedAtIsNotNull(LOCATION)).willReturn(available);
    given(orders.find(ORDER)).willReturn(Optional.of(order()));
    given(broker.print(anyString(), anyString(), any())).willReturn(outcome);
  }

  private List<PrintJob> savedJobs(int count) {
    List<PrintJob> saved = SavedPrintJobs.saved(jobs);
    assertThat(saved).hasSize(count).allSatisfy(job -> assertThat(job.isFinished()).isTrue());
    return saved;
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

  private static OrderView order() {
    return order(OrderStatus.CONFIRMED, 0);
  }

  private static OrderView order(OrderStatus status) {
    return order(status, 0);
  }

  /** The order, with this many extra items on it, for orders too long for one print job. */
  private static OrderView order(int extraItems) {
    return order(OrderStatus.CONFIRMED, extraItems);
  }

  private static OrderView order(OrderStatus status, int extraItems) {
    List<OrderView.Line> lines = new ArrayList<>();
    lines.add(
        new OrderView.Line(
            "Pad Thai", 1, new BigDecimal("13.50"), new BigDecimal("13.50"), List.of(), ""));
    for (int item = 1; item <= extraItems; item++) {
      lines.add(
          new OrderView.Line(
              "Item %d with a long name for the ticket".formatted(item),
              1,
              new BigDecimal("1.00"),
              new BigDecimal("1.00"),
              List.of(),
              ""));
    }
    return new OrderView(
        ORDER,
        LOCATION,
        "DT-1042",
        status,
        NOW,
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
            money("14.85"),
            money("0.00")),
        OrderView.Payment.PAID,
        "");
  }

  private static Money money(String amount) {
    return Money.of(amount, "USD");
  }
}

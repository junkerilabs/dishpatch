package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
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
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderPrinterTest {

  private static final Instant NOW = Instant.parse("2026-12-20T01:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private static final UUID STAFF = UUID.randomUUID();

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
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final Printer kitchen =
      new Printer(LOCATION, "kitchen-1", "Kitchen", PrinterRole.KITCHEN);
  private final Printer counter =
      new Printer(LOCATION, "counter-1", "Counter", PrinterRole.RECEIPT);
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
  void run_whenPrintingIsTurnedOff_printsNothing() {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.empty());
    given(locations.find(LOCATION)).willReturn(Optional.of(location("Suite 2")));

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(jobs, never()).save(any());
  }

  @Test
  void run_whenTheLocationIsGone_printsNothing() {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.of(broker));
    given(locations.find(LOCATION)).willReturn(Optional.empty());

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), any());
  }

  @Test
  void run_automatic_printsEachDocumentOnItsOwnPrintersWithTheSettingsCopies() {
    ready(options(2, 1), List.of(kitchen, counter), PrintOutcome.PRINTED);

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, times(3)).print(anyString(), any());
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
  void run_automatic_whenTheOrderAlreadyPrinted_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(jobs.existsByOrderIdAndReason(ORDER, PrintReason.AUTOMATIC)).willReturn(true);

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), any());
  }

  @Test
  void run_automatic_whenTheOrderIsGone_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.empty());

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), any());
  }

  @Test
  void run_automatic_withEveryDocumentTurnedOff_printsNothing() {
    ready(options(0, 0), List.of(counter), PrintOutcome.PRINTED);

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), any());
  }

  @Test
  void run_reprint_printsOneCopyAndUsesAnyPrinterWhenNoneHasTheRole() {
    ready(options(0, 3), List.of(kitchen), PrintOutcome.TIMED_OUT);

    printer.run(PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    PrintJob job = savedJobs(1).getFirst();
    assertThat(job.getPrinterName()).isEqualTo("Kitchen");
    assertThat(job.getDocument()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
    assertThat(job.getReason()).isEqualTo(PrintReason.REPRINT);
    assertThat(job.getRequestedBy()).contains(STAFF);
    assertThat(job.getOutcome()).isEqualTo(PrintOutcome.TIMED_OUT);
  }

  @Test
  void run_reprint_receiptCarriesTheStoreAndTheOrder() {
    ready(options(0, 1), List.of(counter), PrintOutcome.PRINTED);
    given(locations.find(LOCATION)).willReturn(Optional.of(location("")));

    printer.run(PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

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

    printer.run(PrintTask.test(LOCATION, printerId, STAFF, NOW));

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

    printer.run(PrintTask.test(LOCATION, printerId, STAFF, NOW));

    verify(broker, never()).print(anyString(), any());
  }

  @Test
  void run_automatic_whenTheTaskIsStale_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW.minus(Duration.ofMinutes(31))));

    verify(broker, never()).print(anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_testPage_whenTheTaskIsStale_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    UUID printerId = UUID.randomUUID();
    given(printers.findByIdAndLocationId(printerId, LOCATION)).willReturn(Optional.of(counter));

    printer.run(PrintTask.test(LOCATION, printerId, STAFF, NOW.minus(Duration.ofMinutes(6))));

    verify(broker, never()).print(anyString(), any());
  }

  @Test
  void run_automatic_whenTheOrderWasCancelled_printsNothing() {
    ready(options(1, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(OrderStatus.CANCELLED)));

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), any());
    verify(jobs, never()).save(any());
  }

  @Test
  void run_reprint_whenTheOrderWasCancelled_stillPrints() {
    ready(options(0, 1), List.of(counter), PrintOutcome.PRINTED);
    given(orders.find(ORDER)).willReturn(Optional.of(order(OrderStatus.CANCELLED)));

    printer.run(PrintTask.reprint(LOCATION, ORDER, PrintDocument.CUSTOMER_RECEIPT, STAFF, NOW));

    verify(broker, times(1)).print(anyString(), any());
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

    printer.run(PrintTask.automatic(LOCATION, ORDER, NOW));

    verify(broker, never()).print(anyString(), any());
    assertThat(savedJobs(1).getFirst().getOutcome()).isEqualTo(PrintOutcome.NOT_RECEIVED);
  }

  private void ready(PrintOptions options, List<Printer> available, PrintOutcome outcome) {
    given(brokers.forLocation(LOCATION)).willReturn(Optional.of(broker));
    given(locations.find(LOCATION)).willReturn(Optional.of(location("Suite 2")));
    given(settings.current(LOCATION)).willReturn(options);
    given(printers.findAllByLocationId(LOCATION)).willReturn(available);
    given(orders.find(ORDER)).willReturn(Optional.of(order()));
    given(broker.print(anyString(), any())).willReturn(outcome);
  }

  private List<PrintJob> savedJobs(int count) {
    ArgumentCaptor<PrintJob> saved = ArgumentCaptor.forClass(PrintJob.class);
    verify(jobs, times(count)).save(saved.capture());
    return saved.getAllValues();
  }

  private String printedText() {
    ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
    verify(broker).print(anyString(), bytes.capture());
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
        Currency.getInstance("USD"));
  }

  private static OrderView order() {
    return order(OrderStatus.CONFIRMED);
  }

  private static OrderView order(OrderStatus status) {
    return new OrderView(
        ORDER,
        LOCATION,
        "DT-1042",
        status,
        NOW,
        Optional.empty(),
        Optional.of(new OrderView.Guest("Ana Silva", "ana@example.com", "+12175550123")),
        Optional.empty(),
        List.of(
            new OrderView.Line(
                "Pad Thai", 1, new BigDecimal("13.50"), new BigDecimal("13.50"), List.of(), "")),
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

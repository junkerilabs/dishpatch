package dev.manish.dishpatch.printing.application;

import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.PRINTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.DrawerReports;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.TestPrinters;
import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * An order printed automatically through a real Mosquitto broker to a fake printer (KAN-141). The
 * database side is covered by the controller tests; here the reads are stubbed so the test is about
 * what reaches the printer and what is recorded.
 */
@Testcontainers
class AutoPrintIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ORDER = UUID.randomUUID();
  private static final String TASK_ID = "auto-print-it";

  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final PrintSettings settings = mock(PrintSettings.class);
  private final PrinterRepository printers = mock(PrinterRepository.class);
  private final PrintJobRepository jobs = mock(PrintJobRepository.class);
  private final PrinterBrokers brokers = mock(PrinterBrokers.class);
  private final Printer counter =
      TestPrinters.claimed(new Printer(LOCATION, PRINTER, "Counter", PrinterRole.RECEIPT));
  private MqttPrinterConnection connection;
  private TenantContext.Scope tenant;

  @BeforeEach
  void setUp() {
    tenant = TenantContext.open(UUID.randomUUID());
    SavedPrintJobs.giveIds(jobs);
    given(locations.find(LOCATION)).willReturn(Optional.of(location()));
    given(settings.current(LOCATION)).willReturn(PrintOptions.DEFAULT);
    given(printers.findAllByLocationId(LOCATION)).willReturn(List.of(counter));
    given(orders.find(ORDER)).willReturn(Optional.of(order()));
  }

  @AfterEach
  void tearDown() {
    tenant.close();
    if (connection != null) {
      connection.stop();
    }
  }

  @Test
  void placedOrder_printsItsReceiptOnTheCounterPrinter_andRecordsItPrinted() {
    OrderPrinter printer = printerOver(Duration.ofSeconds(5), 3);
    try (FakePrinter device =
        new FakePrinter(
            BROKER, PRINTER, (n, ticket) -> List.of(reply(3, ticket), reply(4, ticket)))) {

      printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, Instant.now()));

      assertThat(device.jobs()).hasSize(1);
      String printed =
          new String(
              HexFormat.of().parseHex(device.jobs().getFirst().contentHex()),
              StandardCharsets.ISO_8859_1);
      assertThat(printed).contains("DT-1042").containsIgnoringCase("Thai Garden");
    }
    PrintJob job = saved();
    assertThat(job.getDocument()).isEqualTo(PrintDocument.CUSTOMER_RECEIPT);
    assertThat(job.getOutcome()).contains(PrintOutcome.PRINTED);
  }

  @Test
  void placedOrder_withThePrinterOffline_isRecordedAsNotReceived() {
    OrderPrinter printer = printerOver(Duration.ofMillis(300), 1);

    printer.run(TASK_ID, PrintTask.automatic(LOCATION, ORDER, Instant.now()));

    assertThat(saved().getOutcome()).contains(PrintOutcome.NOT_RECEIVED);
  }

  private OrderPrinter printerOver(Duration ackTimeout, int maxAttempts) {
    PrintingSettings broker = BROKER.settings(ackTimeout, maxAttempts);
    connection = new MqttPrinterConnection(broker, message -> {}, cpuId -> true);
    connection.start();
    await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);
    PrintJobs printJobs =
        new PrintJobs(connection, broker, new SimpleMeterRegistry(), Clock.systemUTC());
    given(brokers.forLocation(LOCATION))
        .willReturn(Optional.of(new PrinterBrokers.Route(printJobs, Optional.empty())));
    return new OrderPrinter(
        orders,
        mock(DrawerReports.class),
        locations,
        settings,
        printers,
        jobs,
        brokers,
        broker,
        Clock.systemUTC(),
        mock(PlatformTransactionManager.class),
        new BCryptPasswordEncoder(4),
        new Branding("Coneeko"));
  }

  private PrintJob saved() {
    List<PrintJob> saved = SavedPrintJobs.saved(jobs);
    assertThat(saved).hasSize(1);
    return saved.getFirst();
  }

  private static String reply(int type, String ticketId) {
    String ticket = type == 3 ? "%s-Received".formatted(ticketId) : ticketId;
    return "%d;[%s];9800;%s".formatted(type, PRINTER, ticket);
  }

  private static LocationProfiles.LocationProfile location() {
    return new LocationProfiles.LocationProfile(
        LOCATION,
        "Thai Garden",
        new LocationProfiles.Address("12 Main St", "", "Springfield", "IL", "62704", "US"),
        "+12175550100",
        ZoneId.of("America/Chicago"),
        Currency.getInstance("USD"),
        true);
  }

  private static OrderView order() {
    return new OrderView(
        ORDER,
        LOCATION,
        "DT-1042",
        OrderStatus.CONFIRMED,
        Instant.parse("2026-12-20T01:00:00Z"),
        Optional.empty(),
        Optional.empty(),
        false,
        Optional.empty(),
        Optional.of(new OrderView.Guest("Ana Silva", "ana@example.com", "+12175550123")),
        Optional.empty(),
        List.of(
            new OrderView.Line(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Pad Thai",
                1,
                0,
                new BigDecimal("13.50"),
                new BigDecimal("13.50"),
                List.of(),
                "")),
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
        Optional.empty());
  }

  private static Money money(String amount) {
    return Money.of(amount, "USD");
  }
}

package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.DaySales;
import dev.manish.dishpatch.order.DaySalesReports;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.TillMoney;
import dev.manish.dishpatch.payment.DrawerReport;
import dev.manish.dishpatch.payment.DrawerReports;
import dev.manish.dishpatch.payment.GiftCardSlip;
import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.printing.OrderPrintFailed;
import dev.manish.dishpatch.printing.application.PrinterBrokers.Route;
import dev.manish.dishpatch.printing.domain.ClaimCodePage;
import dev.manish.dishpatch.printing.domain.CustomerReceipt;
import dev.manish.dishpatch.printing.domain.DueTime;
import dev.manish.dishpatch.printing.domain.EscPosBuilder;
import dev.manish.dishpatch.printing.domain.EscPosRenderer;
import dev.manish.dishpatch.printing.domain.KitchenTicket;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintFrame;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.printing.domain.PrintRouting;
import dev.manish.dishpatch.printing.domain.PrintableOrder;
import dev.manish.dishpatch.printing.domain.PrintableStore;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterProfile;
import dev.manish.dishpatch.printing.domain.ReceiptCharset;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import dev.manish.dishpatch.printing.domain.StationPart;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import dev.manish.dishpatch.printing.domain.TestPage;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs print tasks (KAN-141): builds each document, sends it to the location's printers and keeps
 * one {@link PrintJob} per copy sent. A job that fails is recorded, not retried, because sending a
 * whole task again would print the documents that did come out a second time; staff reprint from
 * the history instead.
 *
 * <p>{@link PrintRouting} picks each document's printers. A document none of the location's
 * printers prints is recorded as such, so staff see that it did not print (KAN-290); a location
 * with no printer at all does not use printing, so nothing is recorded there. {@link
 * StationTickets} divides a kitchen ticket among the printers of the stations that make the order
 * (KAN-389).
 *
 * <p>Each printer gets its copies one after another, in order (kitchen ticket before receipt),
 * while different printers print at the same time, so one slow or offline printer never holds up
 * another (KAN-286). A printer known to be offline is recorded as not received without waiting on
 * it. A task that waited too long is recorded as expired instead of printing late, and an automatic
 * print for an order that was cancelled or finished meanwhile is skipped.
 */
public class OrderPrinter {

  private static final Logger LOG = LoggerFactory.getLogger(OrderPrinter.class);

  /** Every location prints on the HS-C830ULWB profile, checked on a real printer (KAN-142). */
  private static final PrinterProfile PROFILE = PrinterProfile.HSPOS_HS_C830ULWB;

  private static final PrinterProfile RECEIPT_PROFILE = PROFILE.forReceipts();

  /** How long a printed claim code works. */
  static final Duration CLAIM_CODE_LIFETIME = Duration.ofMinutes(15);

  private static final SecureRandom RANDOM = new SecureRandom();

  /** How long an order's documents stay worth printing: a ticket half an hour late is noise. */
  static final Duration ORDER_TASK_MAX_AGE = Duration.ofMinutes(30);

  /** How long a test page or claim code stays worth printing: someone is waiting at the printer. */
  static final Duration PRINTER_TASK_MAX_AGE = Duration.ofMinutes(5);

  /** How long a drawer stays worth opening: cash is in someone's hand, and nobody waits longer. */
  static final Duration DRAWER_TASK_MAX_AGE = Duration.ofSeconds(30);

  /** The order states an automatic print still makes sense in. */
  private static final Set<OrderStatus> PRINTABLE =
      EnumSet.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PREPARING);

  /** What staff have to print again. */
  private static final Set<PrintOutcome> NOT_PRINTED =
      EnumSet.of(
          PrintOutcome.RECEIVED_NOT_PRINTED,
          PrintOutcome.TIMED_OUT,
          PrintOutcome.NOT_RECEIVED,
          PrintOutcome.EXPIRED);

  private final OrderLookup orders;
  private final DrawerReports drawers;
  private final DaySalesReports daySales;
  private final GiftCardSlips giftCards;
  private final LocationProfiles locations;
  private final PrintSettings settings;
  private final PrinterRepository printers;
  private final PrinterStations stations;
  private final PrintJobRepository jobs;
  private final PrinterBrokers brokers;
  private final PrintingSettings printing;
  private final Clock clock;
  private final TransactionTemplate inTransaction;
  private final PasswordEncoder passwordEncoder;
  private final Branding branding;
  private final ApplicationEventPublisher events;

  /**
   * Creates the runner.
   *
   * @param orders reads orders
   * @param daySales adds up what a location sold on one day
   * @param drawers reads what drawer sessions came to
   * @param giftCards reads gift cards
   * @param locations reads each location's name, address and time zone
   * @param settings each location's print settings
   * @param printers the printer table
   * @param stations which stations each printer prints for
   * @param jobs the print job history
   * @param brokers picks the broker for a location
   * @param printing how long a silent printer takes to count as offline
   * @param clock the time source
   * @param transactions saves a new claim code in a transaction of its own
   * @param passwordEncoder hashes a new claim code before it is saved
   * @param branding the platform's name for the claim code page
   * @param events hears of an order that did not print
   */
  public OrderPrinter(
      OrderLookup orders,
      DrawerReports drawers,
      DaySalesReports daySales,
      GiftCardSlips giftCards,
      LocationProfiles locations,
      PrintSettings settings,
      PrinterRepository printers,
      PrinterStations stations,
      PrintJobRepository jobs,
      PrinterBrokers brokers,
      PrintingSettings printing,
      Clock clock,
      PlatformTransactionManager transactions,
      PasswordEncoder passwordEncoder,
      Branding branding,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.drawers = drawers;
    this.daySales = daySales;
    this.giftCards = giftCards;
    this.locations = locations;
    this.settings = settings;
    this.printers = printers;
    this.stations = stations;
    this.jobs = jobs;
    this.brokers = brokers;
    this.printing = printing;
    this.clock = clock;
    this.inTransaction = new TransactionTemplate(transactions);
    this.passwordEncoder = passwordEncoder;
    this.branding = branding;
    this.events = events;
  }

  /**
   * Runs one print task. The tenant is already bound by the task runner. A retried task resumes:
   * copies that finished are not sent again, and a copy cut off midway is sent again under its
   * saved ticket id, which the printer does not print twice (KAN-271).
   *
   * @param taskId the task's id, the same on every retry
   * @param task what to print
   * @return true once nothing is left to do; false to run the task again soon, because a printer
   *     does not answer
   */
  public boolean run(String taskId, PrintTask task) {
    Optional<Route> broker = brokers.forLocation(task.locationId());
    Optional<LocationProfile> location = locations.find(task.locationId());
    if (broker.isEmpty() || location.isEmpty()) {
      LOG.warn(
          "Print task for location {} skipped: {}",
          task.locationId(),
          broker.isEmpty() ? "printing is turned off" : "the location is gone");
      return true;
    }
    PrintOptions options = settings.current(task.locationId());
    if (task.reason() == PrintReason.CLAIM_CODE) {
      if (isExpired(task)) {
        // Not recorded, like every claim code print: the manager asks for a new code.
        LOG.warn("Claim code task for location {} expired before it ran", task.locationId());
        return true;
      }
      printClaimCode(broker.get(), task, options);
      return true;
    }
    if (task.reason() == PrintReason.OPEN_DRAWER) {
      return openDrawer(taskId, broker.get(), task);
    }
    List<Copy> copies = new ArrayList<>();
    if (task.document() == PrintDocument.DRAWER_REPORT) {
      List<byte[]> report = drawerReport(location.get(), task.drawerSessionId(), options);
      PrintRouting.printersFor(
              PrintDocument.DRAWER_REPORT, printers.findAllByLocationId(task.locationId()))
          .forEach(
              printer -> copies.add(new Copy(printer, PrintDocument.DRAWER_REPORT, 1, report)));
    } else if (task.document() == PrintDocument.DAY_SALES) {
      List<byte[]> page = daySales(location.get(), task, options);
      PrintRouting.printersFor(
              PrintDocument.DAY_SALES, printers.findAllByLocationId(task.locationId()))
          .forEach(printer -> copies.add(new Copy(printer, PrintDocument.DAY_SALES, 1, page)));
    } else if (task.document() == PrintDocument.GIFT_CARD) {
      List<byte[]> slip = giftCard(location.get(), task.giftCardId(), options);
      PrintRouting.printersFor(
              PrintDocument.GIFT_CARD, printers.findAllByLocationId(task.locationId()))
          .forEach(printer -> copies.add(new Copy(printer, PrintDocument.GIFT_CARD, 1, slip)));
    } else if (task.reason() == PrintReason.TEST) {
      printers
          .findByIdAndLocationId(task.printerId(), task.locationId())
          .filter(Printer::isClaimed)
          .ifPresent(printer ->
              copies.add(
                  new Copy(
                      printer,
                      PrintDocument.TEST_PAGE,
                      1,
                      testPage(location.get(), printer, options))));
    } else {
      Optional<OrderView> order = orders.find(task.orderId());
      if (order.isEmpty()) {
        LOG.warn("Print task for order {} skipped: the order is gone", task.orderId());
        return true;
      }
      // A staff reprint is explicit, so it still runs for any order.
      if (task.reason() == PrintReason.AUTOMATIC && !PRINTABLE.contains(order.get().status())) {
        LOG.warn(
            "Print task for order {} skipped: the order is {}",
            task.orderId(),
            order.get().status());
        return true;
      }
      copies.addAll(orderCopies(taskId, task, order.get(), location.get(), options));
    }
    Sender sender = new Sender(broker.get().jobs(), taskId, task);
    if (isExpired(task)) {
      LOG.warn(
          "Print task for location {} expired before it ran (asked for at {}); {} copies recorded"
              + " as expired",
          task.locationId(),
          task.requestedAt(),
          copies.size());
      copies.forEach(sender::expire);
    } else {
      dispatch(sender, copies);
      if (sender.leftSome()) {
        return false;
      }
    }
    if (task.orderId() != null && jobs.existsByTaskIdAndOutcomeIn(taskId, NOT_PRINTED)) {
      events.publishEvent(new OrderPrintFailed(task.orderId(), task.locationId()));
    }
    return true;
  }

  /**
   * Every copy of every document an order task prints, in printing order. A document no printer
   * prints is recorded here instead.
   */
  private List<Copy> orderCopies(
      String taskId,
      PrintTask task,
      OrderView order,
      LocationProfile profile,
      PrintOptions options) {
    Optional<TillMoney> tillMoney = orders.tillMoney(order.id());
    PrintableOrder whole =
        OrderDocuments.from(
            order,
            orders.customerName(order),
            orders.paymentMethod(order.id()),
            tillMoney,
            profile.timeZone(),
            locale(profile),
            order.requestedTime().map(DueTime::at).orElse(DueTime.UNKNOWN));
    PrintableOrder document =
        Optional.ofNullable(task.paymentId())
            .flatMap(payment -> tillMoney.flatMap(money -> money.paid(payment)))
            .map(paid -> OrderDocuments.ofPayment(whole, order, paid))
            .orElse(whole);
    OrderView toMake =
        task.courseId() == null ? order.inKitchen() : order.ofCourse(task.courseId());
    PrintableStore store = store(profile);
    List<Printer> atLocation = printers.findAllByLocationId(task.locationId());
    List<Copy> copies = new ArrayList<>();
    for (PrintDocument kind : documents(task, options)) {
      List<Printer> chosen = PrintRouting.printersFor(kind, atLocation);
      if (chosen.isEmpty()) {
        if (!atLocation.isEmpty()) {
          recordWithoutPrinter(taskId, task, kind);
        }
        continue;
      }
      int count = task.reason() == PrintReason.REPRINT ? 1 : copies(kind, options);
      if (kind == PrintDocument.KITCHEN_TICKET) {
        if (toMake.lines().isEmpty()) {
          // Every dish waits for its course, or staff took the course off meanwhile.
          continue;
        }
        PrintableOrder ticketDocument =
            kitchenDocument(
                document(toMake, profile).withToCome(OrderDocuments.toCome(order)), toMake, task);
        StationTickets divided = divide(task, toMake, chosen);
        for (StationTickets.Ticket ticket : divided.tickets()) {
          List<byte[]> parts =
              bytes(
                  options,
                  writer ->
                      ticket
                          .part()
                          .map(part -> KitchenTicket.lines(ticketDocument, store, part, writer))
                          .orElseGet(() -> KitchenTicket.lines(ticketDocument, store, writer)));
          Optional<String> stationNames =
              ticket.part().map(StationPart::allStationNames).filter(names -> !names.isEmpty());
          for (int copy = 1; copy <= count; copy++) {
            copies.add(new Copy(ticket.printer(), kind, copy, parts, stationNames));
          }
        }
        continue;
      }
      List<byte[]> parts =
          bytes(
              options,
              RECEIPT_PROFILE,
              writer -> CustomerReceipt.lines(document, store, options.receipt(), writer));
      for (Printer printer : chosen) {
        for (int copy = 1; copy <= count; copy++) {
          copies.add(new Copy(printer, kind, copy, parts));
        }
      }
    }
    return copies;
  }

  /** What the kitchen has to know of an order: nothing of its payments. */
  private PrintableOrder document(OrderView order, LocationProfile profile) {
    return OrderDocuments.from(
        order,
        orders.customerName(order),
        orders.paymentMethod(order.id()),
        Optional.empty(),
        profile.timeZone(),
        locale(profile),
        order.requestedTime().map(DueTime::at).orElse(DueTime.UNKNOWN));
  }

  /** The ticket of a course that was just sent names it on top. */
  private static PrintableOrder kitchenDocument(
      PrintableOrder document, OrderView toMake, PrintTask task) {
    return task.courseId() == null
        ? document
        : document.ofCourse(toMake.lines().getFirst().service().course().orElseThrow().name());
  }

  /** Which of the kitchen's printers prints which part of the order. */
  private StationTickets divide(PrintTask task, OrderView order, List<Printer> kitchen) {
    StationPrinters assigned = stations.of(task.locationId(), kitchen);
    StationTickets divided =
        task.stationId() == null
            ? StationTickets.ofOrder(order, kitchen, assigned)
            : StationTickets.ofStation(order, task.stationId(), kitchen, assigned);
    if (task.stationId() != null && divided.tickets().isEmpty()) {
      LOG.warn(
          "Order {} has nothing of station {} any more; not printed again",
          task.orderId(),
          task.stationId());
    }
    Set<String> unserved = divided.stationsWithoutPrinter();
    if (!unserved.isEmpty()) {
      LOG.warn(
          "Location {} has no printer for the stations {}; the other kitchen tickets have their"
              + " dishes",
          task.locationId(),
          unserved);
    }
    return divided;
  }

  /** Records, once per task, that none of the location's printers prints a document. */
  private void recordWithoutPrinter(String taskId, PrintTask task, PrintDocument kind) {
    if (jobs.existsByTaskIdAndDocumentAndPrinterIdIsNull(taskId, kind)) {
      return;
    }
    LOG.warn("Location {} has no printer for {}; order not printed", task.locationId(), kind);
    jobs.save(
        PrintJob.withoutPrinter(
            taskId, task.locationId(), task.orderId(), kind, task.reason(), task.requestedBy()));
  }

  /** Whether the task waited longer than its kind allows; tasks stored without a time are fresh. */
  private boolean isExpired(PrintTask task) {
    if (task.requestedAt() == null) {
      return false;
    }
    Duration maxAge =
        switch (task.reason()) {
          case TEST, CLAIM_CODE -> PRINTER_TASK_MAX_AGE;
          case OPEN_DRAWER -> DRAWER_TASK_MAX_AGE;
          case AUTOMATIC, REPRINT -> ORDER_TASK_MAX_AGE;
        };
    return task.requestedAt().plus(maxAge).isBefore(clock.instant());
  }

  /**
   * Sends each printer's copies in order, and different printers at the same time on virtual
   * threads, which carry the task's tenant and log fields. Each copy is recorded as it finishes, so
   * a retry after a failure or an interruption resumes where this run stopped.
   */
  private static void dispatch(Sender sender, List<Copy> copies) {
    Map<UUID, List<Copy>> byPrinter = new LinkedHashMap<>();
    for (Copy copy : copies) {
      byPrinter.computeIfAbsent(copy.printer().getId(), id -> new ArrayList<>()).add(copy);
    }
    if (byPrinter.size() <= 1) {
      copies.forEach(sender::send);
      return;
    }
    Optional<UUID> tenant = TenantContext.current();
    Map<String, String> logFields = MDC.getCopyOfContextMap();
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> running = new ArrayList<>();
      for (List<Copy> forOnePrinter : byPrinter.values()) {
        running.add(
            threads.submit(
                () -> inContext(tenant, logFields, () -> forOnePrinter.forEach(sender::send))));
      }
      try {
        for (Future<?> printerRun : running) {
          printerRun.get();
        }
      } catch (InterruptedException e) {
        // Stops the other printers' sends too; each leaves its copy unfinished for the retry.
        threads.shutdownNow();
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Print task was interrupted while sending", e);
      } catch (ExecutionException e) {
        throw new IllegalStateException("Sending a print job failed", e.getCause());
      }
    }
  }

  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private static void inContext(
      Optional<UUID> tenant, Map<String, String> logFields, Runnable action) {
    if (logFields != null) {
      MDC.setContextMap(logFields);
    }
    try (TenantContext.Scope scope =
        tenant.isPresent() ? TenantContext.open(tenant.get()) : () -> {}) {
      action.run();
    } finally {
      MDC.clear();
    }
  }

  /** One copy of a document for one printer, in as many parts as the document takes. */
  private record Copy(
      Printer printer,
      PrintDocument kind,
      int number,
      List<byte[]> parts,
      Optional<String> stationNames) {

    /** A copy of a whole document. */
    Copy(Printer printer, PrintDocument kind, int number, List<byte[]> parts) {
      this(printer, kind, number, parts, Optional.empty());
    }
  }

  /** The documents a task prints: the one asked for, or each one the settings turn on. */
  private static List<PrintDocument> documents(PrintTask task, PrintOptions options) {
    if (task.reason() == PrintReason.REPRINT) {
      return List.of(task.document());
    }
    List<PrintDocument> documents = new ArrayList<>();
    if (options.kitchenCopies() > 0) {
      documents.add(PrintDocument.KITCHEN_TICKET);
    }
    if (options.customerCopies() > 0) {
      documents.add(PrintDocument.CUSTOMER_RECEIPT);
    }
    return List.copyOf(documents);
  }

  private static int copies(PrintDocument document, PrintOptions options) {
    return document == PrintDocument.KITCHEN_TICKET
        ? options.kitchenCopies()
        : options.customerCopies();
  }

  /**
   * Opens the cash drawer plugged into a printer. Like a claim code it is neither recorded nor
   * tried again later: a drawer that stays shut is opened with its key, and one that opens on its
   * own minutes later is a risk. The task's own id is the ticket, so it opens once.
   *
   * @return false to run the task again soon, because the printer does not answer; the next run
   *     still keeps to {@link #DRAWER_TASK_MAX_AGE}
   */
  private boolean openDrawer(String taskId, Route broker, PrintTask task) {
    if (isExpired(task)) {
      LOG.warn("Drawer task for location {} expired before it ran", task.locationId());
      return true;
    }
    Optional<Printer> printer =
        printers
            .findByIdAndLocationId(task.printerId(), task.locationId())
            .filter(Printer::isClaimed);
    if (printer.isEmpty()) {
      return true;
    }
    try {
      broker
          .jobs()
          .print(
              printer.get().commandTopic(),
              taskId,
              new EscPosBuilder(ReceiptCharset.ASCII, 0).openDrawer().build());
      return true;
    } catch (PrinterUnansweredException e) {
      return false;
    }
  }

  private List<byte[]> drawerReport(
      LocationProfile location, UUID sessionId, PrintOptions options) {
    DrawerReport report = drawers.of(sessionId);
    return bytes(
        options,
        writer ->
            DrawerReportPage.lines(
                report, location.name(), location.timeZone(), locale(location), writer));
  }

  private List<byte[]> daySales(LocationProfile location, PrintTask task, PrintOptions options) {
    DaySales sales =
        daySales.of(
            location.id(),
            Optional.ofNullable(task.salesDay()),
            Optional.ofNullable(task.salesOf()));
    return bytes(
        options,
        writer ->
            DaySalesPage.lines(
                sales, location.name(), location.timeZone(), locale(location), writer));
  }

  private List<byte[]> giftCard(LocationProfile location, UUID cardId, PrintOptions options) {
    GiftCardSlip slip = giftCards.of(cardId);
    return bytes(
        options, writer -> GiftCardPage.lines(slip, location.name(), locale(location), writer));
  }

  private List<byte[]> testPage(LocationProfile location, Printer printer, PrintOptions options) {
    return bytes(
        options,
        writer ->
            TestPage.lines(
                location.name(), printer.getName(), clock.instant(), location.timeZone(), writer));
  }

  /**
   * Makes a new claim code, keeps its hash and prints it (KAN-269). How the print went is not
   * recorded or retried: whether a printer answers would tell whoever added it that the printer
   * exists. If the page doesn't come out, the manager asks for a new code, which replaces this one.
   *
   * <p>The printer's row is locked while the code is saved, so a claim made at the same moment is
   * never overwritten, and the code is printed only once it is saved. The code is kept with the
   * broker it is printed through, because it proves something only there; if the location has
   * switched meanwhile, nothing is printed.
   */
  private void printClaimCode(Route broker, PrintTask task, PrintOptions options) {
    Optional<ClaimCode> started =
        inTransaction.execute(status ->
            brokers.stillUses(task.locationId(), broker)
                ? printers
                    .lockByIdAndLocationId(task.printerId(), task.locationId())
                    .filter(printer -> !printer.isClaimed())
                    .map(printer -> startClaim(printer, broker))
                : Optional.empty());
    started.ifPresent(claim -> {
      for (byte[] part :
          bytes(
              options,
              writer ->
                  ClaimCodePage.lines(
                      branding.name(), claim.code(), CLAIM_CODE_LIFETIME.toMinutes(), writer))) {
        try {
          broker.jobs().print(claim.topic(), UUID.randomUUID().toString(), part);
        } catch (PrinterUnansweredException e) {
          LOG.warn("A claim code was not printed: {}", e.getMessage());
          return;
        }
      }
    });
  }

  private ClaimCode startClaim(Printer printer, Route broker) {
    String code = "%08d".formatted(RANDOM.nextInt(100_000_000));
    String hash = passwordEncoder.encode(code);
    Instant expiresAt = clock.instant().plus(CLAIM_CODE_LIFETIME);
    broker
        .ownBrokerId()
        .ifPresentOrElse(
            own -> printer.startClaimOnOwnBroker(own, hash, expiresAt),
            () -> printer.startClaim(hash, expiresAt));
    printers.saveAndFlush(printer);
    return new ClaimCode(printer.commandTopic(), code);
  }

  /** A saved claim code and the printer topic it is printed on. */
  private record ClaimCode(String topic, String code) {}

  /** A document's bytes, in as many parts as one print job each can carry (KAN-271). */
  private static List<byte[]> bytes(
      PrintOptions options, Function<ReceiptWriter, List<ReceiptLine>> lay) {
    return bytes(options, PROFILE, lay);
  }

  private static List<byte[]> bytes(
      PrintOptions options,
      PrinterProfile profile,
      Function<ReceiptWriter, List<ReceiptLine>> lay) {
    List<ReceiptLine> lines = lay.apply(new ReceiptWriter(options.charset(), profile));
    return EscPosRenderer.renderInParts(
        lines, profile, options.charset(), options.codeTable(), PrintFrame.MAX_DOCUMENT_BYTES);
  }

  /** How the location writes money: English, in the location's country. */
  private static Locale locale(LocationProfile location) {
    return Locale.of("en", location.address().countryCode());
  }

  private static PrintableStore store(LocationProfile location) {
    LocationProfiles.Address address = location.address();
    List<String> lines = new ArrayList<>();
    lines.add(address.line1());
    if (!address.line2().isBlank()) {
      lines.add(address.line2());
    }
    lines.add("%s, %s %s".formatted(address.city(), address.region(), address.postalCode()));
    return new PrintableStore(location.name(), lines, location.phone(), "");
  }

  /** Sends documents and records each copy, before and after sending it. */
  private final class Sender {

    /** Outcomes from best to worst; a copy in parts takes its worst part's. */
    private static final List<PrintOutcome> WORST_LAST =
        List.of(
            PrintOutcome.PRINTED,
            PrintOutcome.DISCARDED,
            PrintOutcome.RECEIVED_NOT_PRINTED,
            PrintOutcome.TIMED_OUT,
            PrintOutcome.NOT_RECEIVED);

    private final PrintJobs broker;
    private final String taskId;
    private final PrintTask task;

    /**
     * The printers that do not answer while earlier tickets wait for them; the rest of their copies
     * is left for later.
     */
    private final Set<UUID> unanswered = ConcurrentHashMap.newKeySet();

    Sender(PrintJobs broker, String taskId, PrintTask task) {
      this.broker = broker;
      this.taskId = taskId;
      this.task = task;
    }

    /** Whether some copies were left for the task's next run. */
    boolean leftSome() {
      return !unanswered.isEmpty();
    }

    /** Records a copy as expired, unless an earlier run already finished it. */
    void expire(Copy copy) {
      unfinished(copy)
          .ifPresent(expired -> {
            expired.finish(PrintOutcome.EXPIRED);
            jobs.save(expired);
          });
    }

    void send(Copy copy) {
      if (unanswered.contains(copy.printer().getId())) {
        return;
      }
      try {
        sendNow(copy);
      } catch (PrinterUnansweredException e) {
        // The copy stays unfinished, and goes out under the same ticket id at the next run.
        unanswered.add(copy.printer().getId());
        LOG.info(
            "Copy for printer {} left for later: {}", copy.printer().getName(), e.getMessage());
      }
    }

    private void sendNow(Copy copy) {
      Optional<PrintJob> earlier =
          jobs.findByTaskIdAndPrinterIdAndDocumentAndCopyNumber(
              taskId, copy.printer().getId(), copy.kind(), copy.number());
      if (earlier.isPresent() && earlier.get().isFinished()) {
        return;
      }
      boolean resumed = earlier.isPresent();
      PrintJob job = earlier.orElseGet(() -> jobs.save(newJob(copy)));
      Printer printer = copy.printer();
      List<byte[]> parts = copy.parts();
      if (isKnownOffline(printer)) {
        // Waiting out every acknowledgement timeout would only hold up this printer's other copies.
        LOG.warn("Printer {} is offline; recording the copy as not received", printer.getName());
        job.finish(PrintOutcome.NOT_RECEIVED);
        jobs.save(job);
        return;
      }
      PrintOutcome outcome = PrintOutcome.PRINTED;
      for (int part = 0; part < parts.size(); part++) {
        String ticketId =
            parts.size() == 1 ? job.getId().toString() : "%s-%d".formatted(job.getId(), part + 1);
        PrintOutcome sent = broker.print(printer.commandTopic(), ticketId, parts.get(part));
        if (Thread.currentThread().isInterrupted()) {
          // The wait was cut short, so how the copy ended is unknown. It stays unfinished, and the
          // retry sends it again under the same ticket id, which the printer prints only once.
          throw new IllegalStateException("Print task was interrupted while sending");
        }
        // Sent again after a crash, a part the printer already printed comes back as discarded.
        if (resumed && sent == PrintOutcome.DISCARDED) {
          sent = PrintOutcome.PRINTED;
        }
        if (WORST_LAST.indexOf(sent) > WORST_LAST.indexOf(outcome)) {
          outcome = sent;
        }
      }
      job.finish(outcome);
      jobs.save(job);
    }

    private Optional<PrintJob> unfinished(Copy copy) {
      Optional<PrintJob> earlier =
          jobs.findByTaskIdAndPrinterIdAndDocumentAndCopyNumber(
              taskId, copy.printer().getId(), copy.kind(), copy.number());
      if (earlier.isPresent() && earlier.get().isFinished()) {
        return Optional.empty();
      }
      return Optional.of(earlier.orElseGet(() -> newJob(copy)));
    }

    private PrintJob newJob(Copy copy) {
      PrintJob job =
          new PrintJob(
              taskId,
              copy.number(),
              task.orderId(),
              copy.printer(),
              copy.kind(),
              task.reason(),
              task.requestedBy());
      copy.stationNames().ifPresent(job::forStations);
      return job;
    }

    /**
     * Seen before and silent for longer than the offline limit. A printer never heard from is still
     * tried: it may have been added moments ago.
     */
    private boolean isKnownOffline(Printer printer) {
      return printer.getLastSeenAt().isPresent()
          && !printer.isOnline(clock.instant(), printing.offlineAfter());
    }
  }
}

package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.printing.domain.CustomerReceipt;
import dev.manish.dishpatch.printing.domain.DueTime;
import dev.manish.dishpatch.printing.domain.EscPosRenderer;
import dev.manish.dishpatch.printing.domain.KitchenTicket;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.printing.domain.PrintableOrder;
import dev.manish.dishpatch.printing.domain.PrintableStore;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterProfile;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.ReceiptLine;
import dev.manish.dishpatch.printing.domain.ReceiptWriter;
import dev.manish.dishpatch.printing.domain.TestPage;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs print tasks (KAN-141): builds each document, sends it to the location's printers and keeps
 * one {@link PrintJob} per copy sent. A job that fails is recorded, not retried, because sending a
 * whole task again would print the documents that did come out a second time; staff reprint from
 * the history instead.
 *
 * <p>A document goes to the printers whose role matches it: kitchen tickets to kitchen printers,
 * receipts to receipt printers. A location with no printer of that role prints it on all its
 * printers, so a one-printer counter still gets both.
 */
public class OrderPrinter {

  private static final Logger LOG = LoggerFactory.getLogger(OrderPrinter.class);

  /** Every location prints on the HS-C830ULWB profile, checked on a real printer (KAN-142). */
  private static final PrinterProfile PROFILE = PrinterProfile.HSPOS_HS_C830ULWB;

  // Stale-task expiry (KAN-286): a kitchen ticket printed half an hour late is worse than none,
  // and a test page is only useful while someone stands at the printer.
  private static final Duration ORDER_TASK_MAX_AGE = Duration.ofMinutes(30);
  private static final Duration TEST_TASK_MAX_AGE = Duration.ofMinutes(5);

  /** The most copies one task sends, so fan-out cannot amplify load without bound (KAN-286). */
  private static final int MAX_SENDS_PER_TASK = 20;

  /** Order states an automatic print still makes sense in; cancelled or finished orders skip. */
  private static final Set<OrderStatus> PRINTABLE =
      EnumSet.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.PREPARING);

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final PrintSettings settings;
  private final PrinterRepository printers;
  private final PrintJobRepository jobs;
  private final PrinterBrokers brokers;
  private final PrintingSettings printing;
  private final Clock clock;

  /**
   * Creates the runner.
   *
   * @param orders reads orders
   * @param locations reads each location's name, address and time zone
   * @param settings each location's print settings
   * @param printers the printer table
   * @param jobs the print job history
   * @param brokers picks the broker for a location
   * @param printing the broker settings, for how long a printer may stay silent before it counts as
   *     offline
   * @param clock the time source
   */
  public OrderPrinter(
      OrderLookup orders,
      LocationProfiles locations,
      PrintSettings settings,
      PrinterRepository printers,
      PrintJobRepository jobs,
      PrinterBrokers brokers,
      PrintingSettings printing,
      Clock clock) {
    this.orders = orders;
    this.locations = locations;
    this.settings = settings;
    this.printers = printers;
    this.jobs = jobs;
    this.brokers = brokers;
    this.printing = printing;
    this.clock = clock;
  }

  /**
   * Runs one print task. The tenant is already bound by the task runner.
   *
   * @param task what to print
   */
  public void run(PrintTask task) {
    if (isExpired(task)) {
      LOG.warn(
          "Print task for location {} expired before it ran (requested at {}); not printing",
          task.locationId(),
          task.requestedAt());
      return;
    }
    Optional<PrintJobs> broker = brokers.forLocation(task.locationId());
    Optional<LocationProfile> location = locations.find(task.locationId());
    if (broker.isEmpty() || location.isEmpty()) {
      LOG.warn(
          "Print task for location {} skipped: {}",
          task.locationId(),
          broker.isEmpty() ? "printing is turned off" : "the location is gone");
      return;
    }
    PrintOptions options = settings.current(task.locationId());
    List<Send> sends = new ArrayList<>();
    if (task.reason() == PrintReason.TEST) {
      printers
          .findByIdAndLocationId(task.printerId(), task.locationId())
          .ifPresent(printer ->
              sends.add(
                  new Send(
                      printer,
                      PrintDocument.TEST_PAGE,
                      testPage(location.get(), printer, options))));
      dispatch(broker.get(), task, sends);
      return;
    }
    if (task.reason() == PrintReason.AUTOMATIC
        && jobs.existsByOrderIdAndReason(task.orderId(), PrintReason.AUTOMATIC)) {
      return;
    }
    Optional<OrderView> order = orders.find(task.orderId());
    if (order.isEmpty()) {
      LOG.warn("Print task for order {} skipped: the order is gone", task.orderId());
      return;
    }
    // State recheck (KAN-286): an automatic print for an order cancelled or finished while the
    // task waited must not reach the kitchen. A staff reprint is explicit, so it still runs.
    if (task.reason() == PrintReason.AUTOMATIC && !PRINTABLE.contains(order.get().status())) {
      LOG.warn(
          "Print task for order {} skipped: the order is {}", task.orderId(), order.get().status());
      return;
    }
    LocationProfile profile = location.get();
    PrintableOrder document =
        OrderDocuments.from(
            order.get(), profile.timeZone(), locale(profile), new DueTime.Unknown());
    PrintableStore store = store(profile);
    List<Printer> available = printers.findAllByLocationId(task.locationId());
    for (PrintDocument kind : documents(task, options)) {
      int copies = task.reason() == PrintReason.REPRINT ? 1 : copies(kind, options);
      byte[] rendered = render(kind, document, store, options);
      for (Printer printer : printersFor(kind, available)) {
        for (int copy = 0; copy < copies; copy++) {
          sends.add(new Send(printer, kind, rendered));
        }
      }
    }
    dispatch(broker.get(), task, sends);
  }

  /** Whether the task waited longer than its kind allows; old stored tasks count as fresh. */
  private boolean isExpired(PrintTask task) {
    if (task.requestedAt() == null) {
      return false;
    }
    Duration maxAge = task.reason() == PrintReason.TEST ? TEST_TASK_MAX_AGE : ORDER_TASK_MAX_AGE;
    return task.requestedAt().plus(maxAge).isBefore(clock.instant());
  }

  /**
   * Sends every copy concurrently on virtual threads, bounded per task, then records the jobs in
   * order on this thread (KAN-286). One slow or offline printer no longer holds up the copies
   * behind it, and a printer known to be offline is recorded at once instead of burning every
   * acknowledgement timeout. A printer never heard from is still tried: it may have just been added
   * and not heartbeated yet.
   */
  private void dispatch(PrintJobs broker, PrintTask task, List<Send> sends) {
    List<Send> bounded = sends;
    if (sends.size() > MAX_SENDS_PER_TASK) {
      LOG.warn(
          "Print task for location {} asked for {} sends; sending the first {}",
          task.locationId(),
          sends.size(),
          MAX_SENDS_PER_TASK);
      bounded = sends.subList(0, MAX_SENDS_PER_TASK);
    }
    List<Callable<PrintOutcome>> calls =
        bounded.stream().map(send -> (Callable<PrintOutcome>) () -> sendOne(broker, send)).toList();
    List<PrintOutcome> outcomes = new ArrayList<>();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (Future<PrintOutcome> future : executor.invokeAll(calls)) {
        outcomes.add(future.get());
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.warn("Print task for location {} was interrupted while sending", task.locationId());
      return;
    } catch (ExecutionException e) {
      // sendOne records printer outcomes instead of throwing; anything here is a defect, and
      // rethrowing lets db-scheduler retry the task rather than silently losing the jobs.
      throw new IllegalStateException("Sending a print job failed unexpectedly", e.getCause());
    }
    for (int i = 0; i < bounded.size(); i++) {
      Send send = bounded.get(i);
      jobs.save(
          new PrintJob(
              task.orderId(),
              send.printer(),
              send.kind(),
              task.reason(),
              task.requestedBy(),
              outcomes.get(i)));
    }
  }

  /** One copy: fast-fail a printer known to be offline, otherwise publish and await the outcome. */
  private PrintOutcome sendOne(PrintJobs broker, Send send) {
    Printer printer = send.printer();
    Instant now = clock.instant();
    if (printer.getLastSeenAt().isPresent() && !printer.isOnline(now, printing.offlineAfter())) {
      LOG.warn("Printer {} is offline; recording the job as not received", printer.getName());
      return PrintOutcome.NOT_RECEIVED;
    }
    return broker.print(printer.commandTopic(), send.document());
  }

  /** One copy to send: a printer, the document kind, and its rendered bytes. */
  private static final class Send {
    private final Printer printer;
    private final PrintDocument kind;
    private final byte[] document;

    private Send(Printer printer, PrintDocument kind, byte[] document) {
      this.printer = printer;
      this.kind = kind;
      this.document = document.clone();
    }

    private Printer printer() {
      return printer;
    }

    private PrintDocument kind() {
      return kind;
    }

    private byte[] document() {
      return document.clone();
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

  private static List<Printer> printersFor(PrintDocument document, List<Printer> available) {
    PrinterRole role =
        document == PrintDocument.KITCHEN_TICKET ? PrinterRole.KITCHEN : PrinterRole.RECEIPT;
    List<Printer> matching = available.stream().filter(p -> p.getRole() == role).toList();
    return matching.isEmpty() ? available : matching;
  }

  private static byte[] render(
      PrintDocument kind, PrintableOrder order, PrintableStore store, PrintOptions options) {
    return bytes(
        options,
        writer ->
            kind == PrintDocument.KITCHEN_TICKET
                ? KitchenTicket.lines(order, store, writer)
                : CustomerReceipt.lines(order, store, options.receipt(), writer));
  }

  private byte[] testPage(LocationProfile location, Printer printer, PrintOptions options) {
    return bytes(
        options,
        writer ->
            TestPage.lines(
                location.name(), printer.getName(), clock.instant(), location.timeZone(), writer));
  }

  private static byte[] bytes(
      PrintOptions options, Function<ReceiptWriter, List<ReceiptLine>> lay) {
    List<ReceiptLine> lines = lay.apply(new ReceiptWriter(options.charset(), PROFILE));
    return EscPosRenderer.render(lines, PROFILE, options.charset(), options.codeTable());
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
}

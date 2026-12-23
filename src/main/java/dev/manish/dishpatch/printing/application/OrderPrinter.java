package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.printing.domain.ClaimCodePage;
import dev.manish.dishpatch.printing.domain.CustomerReceipt;
import dev.manish.dishpatch.printing.domain.DueTime;
import dev.manish.dishpatch.printing.domain.EscPosRenderer;
import dev.manish.dishpatch.printing.domain.KitchenTicket;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintFrame;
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
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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

  /** How long a printed claim code works. */
  static final Duration CLAIM_CODE_LIFETIME = Duration.ofMinutes(15);

  private static final SecureRandom RANDOM = new SecureRandom();

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final PrintSettings settings;
  private final PrinterRepository printers;
  private final PrintJobRepository jobs;
  private final PrinterBrokers brokers;
  private final PrintingSettings printing;
  private final Clock clock;
  private final TransactionTemplate inTransaction;
  private final PasswordEncoder passwordEncoder;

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
   * @param transactions saves a new claim code in a transaction of its own
   * @param passwordEncoder hashes a new claim code before it is saved
   */
  public OrderPrinter(
      OrderLookup orders,
      LocationProfiles locations,
      PrintSettings settings,
      PrinterRepository printers,
      PrintJobRepository jobs,
      PrinterBrokers brokers,
      PrintingSettings printing,
      Clock clock,
      PlatformTransactionManager transactions,
      PasswordEncoder passwordEncoder) {
    this.orders = orders;
    this.locations = locations;
    this.settings = settings;
    this.printers = printers;
    this.jobs = jobs;
    this.brokers = brokers;
    this.printing = printing;
    this.clock = clock;
    this.inTransaction = new TransactionTemplate(transactions);
    this.passwordEncoder = passwordEncoder;
  }

  /**
   * Runs one print task. The tenant is already bound by the task runner. A retried task resumes:
   * copies that finished are not sent again, and a copy cut off midway is sent again under its
   * saved ticket id, which the printer does not print twice (KAN-271).
   *
   * @param taskId the task's id, the same on every retry
   * @param task what to print
   */
  public void run(String taskId, PrintTask task) {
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
    Sender sender = new Sender(broker.get(), taskId, task);
    if (task.reason() == PrintReason.CLAIM_CODE) {
      printClaimCode(broker.get(), task, options);
      return;
    }
    if (task.reason() == PrintReason.TEST) {
      printers
          .findByIdAndLocationId(task.printerId(), task.locationId())
          .filter(Printer::isClaimed)
          .ifPresent(printer -> sender.send(printer, testPage(location.get(), printer, options)));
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
    List<Printer> available = printers.findAllByLocationIdAndClaimedAtIsNotNull(task.locationId());
    List<Send> sends = new ArrayList<>();
    for (PrintDocument kind : documents(task, options)) {
      int copies = task.reason() == PrintReason.REPRINT ? 1 : copies(kind, options);
      List<byte[]> rendered = render(kind, document, store, options);
      for (Printer printer : printersFor(kind, available)) {
        for (int copy = 1; copy <= copies; copy++) {
          sends.add(new Send(printer, kind, copy, rendered));
        }
      }
    }
    dispatch(sender, task, sends);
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
   * Sends the copies bounded per task (KAN-286), concurrently across printers on virtual threads
   * and in order on each printer, so one slow or offline printer no longer holds up the copies for
   * the others while a printer's own copies stay in sequence. Jobs are recorded in send order
   * before anything is sent, as a retried task resumes from them (KAN-271).
   */
  private void dispatch(Sender sender, PrintTask task, List<Send> sends) {
    List<Send> bounded = sends;
    if (sends.size() > MAX_SENDS_PER_TASK) {
      LOG.warn(
          "Print task for location {} asked for {} sends; sending the first {}",
          task.locationId(),
          sends.size(),
          MAX_SENDS_PER_TASK);
      bounded = sends.subList(0, MAX_SENDS_PER_TASK);
    }
    Map<UUID, List<Sender.Prepared>> byPrinter = new LinkedHashMap<>();
    for (Send send : bounded) {
      sender
          .prepare(send.printer(), send.kind(), send.copy(), send.parts())
          .ifPresent(prepared ->
              byPrinter
                  .computeIfAbsent(send.printer().getId(), id -> new ArrayList<>())
                  .add(prepared));
    }
    List<Callable<Void>> calls =
        byPrinter.values().stream()
            .map(group ->
                (Callable<Void>)
                    () -> {
                      group.forEach(sender::send);
                      return null;
                    })
            .toList();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (Future<Void> future : executor.invokeAll(calls)) {
        future.get();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.warn("Print task for location {} was interrupted while sending", task.locationId());
    } catch (ExecutionException e) {
      // Sending records printer outcomes instead of throwing; anything here is a defect, and
      // rethrowing lets db-scheduler retry the task, which resumes the unfinished copies.
      throw new IllegalStateException("Sending a print job failed unexpectedly", e.getCause());
    }
  }

  /** One copy to send: a printer, the document kind, its copy number, and its rendered parts. */
  private static final class Send {
    private final Printer printer;
    private final PrintDocument kind;
    private final int copy;
    private final List<byte[]> parts;

    private Send(Printer printer, PrintDocument kind, int copy, List<byte[]> parts) {
      this.printer = printer;
      this.kind = kind;
      this.copy = copy;
      this.parts = parts.stream().map(byte[]::clone).toList();
    }

    private Printer printer() {
      return printer;
    }

    private PrintDocument kind() {
      return kind;
    }

    private int copy() {
      return copy;
    }

    private List<byte[]> parts() {
      return parts;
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

  private static List<byte[]> render(
      PrintDocument kind, PrintableOrder order, PrintableStore store, PrintOptions options) {
    return bytes(
        options,
        writer ->
            kind == PrintDocument.KITCHEN_TICKET
                ? KitchenTicket.lines(order, store, writer)
                : CustomerReceipt.lines(order, store, options.receipt(), writer));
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
   * never overwritten, and the code is printed only once it is saved.
   */
  private void printClaimCode(PrintJobs broker, PrintTask task, PrintOptions options) {
    Optional<ClaimCode> started =
        inTransaction.execute(status ->
            printers
                .lockByIdAndLocationId(task.printerId(), task.locationId())
                .filter(printer -> !printer.isClaimed())
                .map(this::startClaim));
    started.ifPresent(claim -> {
      for (byte[] part :
          bytes(
              options,
              writer ->
                  ClaimCodePage.lines(claim.code(), CLAIM_CODE_LIFETIME.toMinutes(), writer))) {
        broker.print(claim.topic(), UUID.randomUUID().toString(), part);
      }
    });
  }

  private ClaimCode startClaim(Printer printer) {
    String code = "%08d".formatted(RANDOM.nextInt(100_000_000));
    printer.startClaim(passwordEncoder.encode(code), clock.instant().plus(CLAIM_CODE_LIFETIME));
    printers.saveAndFlush(printer);
    return new ClaimCode(printer.commandTopic(), code);
  }

  /** A saved claim code and the printer topic it is printed on. */
  private record ClaimCode(String topic, String code) {}

  /** A document's bytes, in as many parts as one print job each can carry (KAN-271). */
  private static List<byte[]> bytes(
      PrintOptions options, Function<ReceiptWriter, List<ReceiptLine>> lay) {
    List<ReceiptLine> lines = lay.apply(new ReceiptWriter(options.charset(), PROFILE));
    return EscPosRenderer.renderInParts(
        lines, PROFILE, options.charset(), options.codeTable(), PrintFrame.MAX_DOCUMENT_BYTES);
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

    Sender(PrintJobs broker, String taskId, PrintTask task) {
      this.broker = broker;
      this.taskId = taskId;
      this.task = task;
    }

    /** A copy recorded before sending, ready to send or resume. */
    private final class Prepared {
      private final Printer printer;
      private final List<byte[]> parts;
      private final PrintJob job;
      private final boolean resumed;

      private Prepared(Printer printer, List<byte[]> parts, PrintJob job, boolean resumed) {
        this.printer = printer;
        this.parts = parts;
        this.job = job;
        this.resumed = resumed;
      }
    }

    /** Records a copy before it is sent, unless an earlier run of this task already finished it. */
    Optional<Prepared> prepare(Printer printer, PrintDocument kind, int copy, List<byte[]> parts) {
      Optional<PrintJob> earlier =
          jobs.findByTaskIdAndPrinterIdAndDocumentAndCopyNumber(
              taskId, printer.getId(), kind, copy);
      if (earlier.isPresent() && earlier.get().isFinished()) {
        return Optional.empty();
      }
      PrintJob job =
          earlier.orElseGet(() ->
              jobs.save(
                  new PrintJob(
                      taskId,
                      copy,
                      task.orderId(),
                      printer,
                      kind,
                      task.reason(),
                      task.requestedBy())));
      return Optional.of(new Prepared(printer, parts, job, earlier.isPresent()));
    }

    void send(Printer printer, List<byte[]> document) {
      prepare(printer, PrintDocument.TEST_PAGE, 1, document).ifPresent(this::send);
    }

    void send(Prepared prepared) {
      Printer printer = prepared.printer;
      List<byte[]> parts = prepared.parts;
      PrintJob job = prepared.job;
      boolean resumed = prepared.resumed;
      // A printer known to be offline is recorded at once instead of burning every
      // acknowledgement timeout (KAN-286). A printer never heard from is still tried: it may
      // have just been added and not heartbeated yet.
      if (printer.getLastSeenAt().isPresent()
          && !printer.isOnline(clock.instant(), printing.offlineAfter())) {
        LOG.warn("Printer {} is offline; recording the job as not received", printer.getName());
        job.finish(PrintOutcome.NOT_RECEIVED);
        jobs.save(job);
        return;
      }
      PrintOutcome outcome = PrintOutcome.PRINTED;
      for (int part = 0; part < parts.size(); part++) {
        String ticketId =
            parts.size() == 1 ? job.getId().toString() : "%s-%d".formatted(job.getId(), part + 1);
        PrintOutcome sent = broker.print(printer.commandTopic(), ticketId, parts.get(part));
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
  }
}

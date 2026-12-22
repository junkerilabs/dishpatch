package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderLookup;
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
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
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

  /** How long a printed claim code works. */
  static final Duration CLAIM_CODE_LIFETIME = Duration.ofMinutes(15);

  private static final SecureRandom RANDOM = new SecureRandom();

  private final OrderLookup orders;
  private final LocationProfiles locations;
  private final PrintSettings settings;
  private final PrinterRepository printers;
  private final PrintJobRepository jobs;
  private final PrinterBrokers brokers;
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
      Clock clock,
      PlatformTransactionManager transactions,
      PasswordEncoder passwordEncoder) {
    this.orders = orders;
    this.locations = locations;
    this.settings = settings;
    this.printers = printers;
    this.jobs = jobs;
    this.brokers = brokers;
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
    LocationProfile profile = location.get();
    PrintableOrder document =
        OrderDocuments.from(
            order.get(), profile.timeZone(), locale(profile), new DueTime.Unknown());
    PrintableStore store = store(profile);
    List<Printer> available = printers.findAllByLocationIdAndClaimedAtIsNotNull(task.locationId());
    for (PrintDocument kind : documents(task, options)) {
      int copies = task.reason() == PrintReason.REPRINT ? 1 : copies(kind, options);
      for (Printer printer : printersFor(kind, available)) {
        for (int copy = 1; copy <= copies; copy++) {
          sender.send(printer, kind, copy, render(kind, document, store, options));
        }
      }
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
    ClaimCode started =
        inTransaction.execute(status ->
            printers
                .lockByIdAndLocationId(task.printerId(), task.locationId())
                .filter(printer -> !printer.isClaimed())
                .map(this::startClaim)
                .orElse(null));
    if (started == null) {
      return;
    }
    for (byte[] part :
        bytes(
            options,
            writer ->
                ClaimCodePage.lines(started.code(), CLAIM_CODE_LIFETIME.toMinutes(), writer))) {
      broker.print(started.topic(), UUID.randomUUID().toString(), part);
    }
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

    void send(Printer printer, List<byte[]> document) {
      send(printer, PrintDocument.TEST_PAGE, 1, document);
    }

    void send(Printer printer, PrintDocument kind, int copy, List<byte[]> parts) {
      Optional<PrintJob> earlier =
          jobs.findByTaskIdAndPrinterIdAndDocumentAndCopyNumber(
              taskId, printer.getId(), kind, copy);
      if (earlier.isPresent() && earlier.get().isFinished()) {
        return;
      }
      boolean resumed = earlier.isPresent();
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

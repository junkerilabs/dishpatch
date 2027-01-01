package dev.manish.dishpatch.printing.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.CourseSent;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.CashDrawerUsed;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintRouting;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asks for printing (KAN-141). Each request becomes a print task scheduled in the caller's
 * transaction (ADR 0013), so a rolled-back order prints nothing, and the slow work of talking to
 * printers runs after the commit, away from the request.
 */
public class PrintRequests {

  /**
   * Where an order goes when the location takes it on: accepted by staff or automatically
   * (KAN-306), or straight to the kitchen when a late card payment is recovered (KAN-108).
   */
  private static final Set<OrderStatus> ACCEPTED =
      EnumSet.of(OrderStatus.CONFIRMED, OrderStatus.PREPARING);

  private final SchedulerClient scheduler;
  private final PrintSettings settings;
  private final OrderLookup orders;
  private final PrinterRepository printers;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param scheduler db-scheduler's client
   * @param settings each location's print settings
   * @param orders reads orders
   * @param printers the printer table
   * @param events publishes the audit events of reprints and test pages
   * @param clock the time source
   */
  public PrintRequests(
      SchedulerClient scheduler,
      PrintSettings settings,
      OrderLookup orders,
      PrinterRepository printers,
      ApplicationEventPublisher events,
      Clock clock) {
    this.scheduler = scheduler;
    this.settings = settings;
    this.orders = orders;
    this.printers = printers;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Prints a new order at locations that print on placement. An order waiting for its card payment
   * is not printed here, so the kitchen never makes an unpaid order; it prints once the payment is
   * recorded.
   *
   * @param event the new order
   */
  @EventListener
  public void onOrderPlaced(OrderPlaced event) {
    if (awaitsCardPayment(event.orderId())) {
      return;
    }
    printAutomatically(event.locationId(), event.orderId(), AutoPrint.ON_PLACED);
  }

  /**
   * Prints a card order at locations that print on placement once its payment is recorded, since
   * {@link #onOrderPlaced} skipped it while it waited. The payment leaves the order {@code
   * PENDING}, so no status change does this. The order module publishes this once per order and
   * never for a cancelled one.
   *
   * @param event the recorded payment
   */
  @EventListener
  public void onOrderPaid(OrderPaid event) {
    printAutomatically(event.locationId(), event.orderId(), AutoPrint.ON_PLACED);
  }

  /**
   * Prints an order when the location takes it on, at locations that print on acceptance: the first
   * move out of {@code PENDING} into {@code CONFIRMED} or {@code PREPARING}. Later moves, a
   * repeated event or a recovered payment arriving twice add nothing, because there is one task per
   * order and the runner skips an order that already printed automatically.
   *
   * <p>An order for a later time prints when the kitchen has to start it, or as soon as staff start
   * preparing it (KAN-301). Cancelling it needs nothing here: the runner skips a cancelled order.
   *
   * @param event the status change
   */
  @EventListener
  public void onOrderStatusChanged(OrderStatusChanged event) {
    if (event.from() == OrderStatus.PENDING && ACCEPTED.contains(event.to())) {
      printAutomatically(event.locationId(), event.orderId(), AutoPrint.ON_ACCEPTED);
    }
    if (event.to() == OrderStatus.PREPARING && !event.undone()) {
      moveTicket(event.locationId(), event.orderId());
    }
  }

  /**
   * Moves the ticket still to print when staff move its order to another time (KAN-301).
   *
   * @param event the order's new time
   */
  @EventListener
  public void onOrderTimeChanged(OrderTimeChanged event) {
    moveTicket(event.locationId(), event.orderId());
  }

  /**
   * Prints an order that staff changed again for the kitchen, at locations that print orders by
   * themselves, once the ticket before the change went out. The ticket names what changed. An order
   * for later has its one ticket still to come, which then holds the change.
   *
   * @param event the change
   */
  @EventListener
  public void onOrderChangedByStaff(OrderChangedByStaff event) {
    if (event.timeChanged()) {
      moveTicket(event.locationId(), event.orderId());
    }
    Instant now = clock.instant();
    if (event.forKitchen() && printsChanges(event.locationId(), event.orderId(), now)) {
      schedule(
          "changed:%s:%s".formatted(event.orderId(), UUID.randomUUID()),
          PrintTask.reprint(
              event.locationId(),
              event.orderId(),
              PrintDocument.KITCHEN_TICKET,
              event.staffId(),
              now),
          now);
    }
  }

  /**
   * Prints a course that staff just gave to the kitchen, at locations that print orders by
   * themselves: only its dishes, because the others were printed before.
   *
   * @param event the course
   */
  @EventListener
  public void onCourseSent(CourseSent event) {
    Instant now = clock.instant();
    if (printsChanges(event.locationId(), event.orderId(), now)) {
      schedule(
          "course:%s:%s".formatted(event.orderId(), UUID.randomUUID()),
          PrintTask.course(
              event.locationId(), event.orderId(), event.courseId(), event.staffId(), now),
          now);
    }
  }

  /** Whether a change to an order prints by itself. An order for later has its ticket to come. */
  private boolean printsChanges(UUID locationId, UUID orderId, Instant now) {
    return settings.current(locationId).autoPrint() != AutoPrint.OFF
        && !isPrintedElsewhere(orderId)
        && !kitchenTime(orderId).isAfter(now)
        && hasPrinterFor(PrintDocument.KITCHEN_TICKET, locationId);
  }

  /**
   * Prints one document of an order again on the location's printers.
   *
   * @param locationId the location
   * @param orderId the order
   * @param document the document
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NOT_FOUND} when the location has no such order, and {@code
   *     NO_PRINTER_FOR_DOCUMENT} when none of its printers prints the document
   */
  @Transactional
  public void reprint(UUID locationId, UUID orderId, PrintDocument document, UUID requestedBy) {
    if (document == null || !document.isOfOrder()) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED,
          "document must be KITCHEN_TICKET or CUSTOMER_RECEIPT.");
    }
    find(locationId, orderId);
    requirePrinterFor(document, locationId);
    Instant now = clock.instant();
    scheduleReprint(PrintTask.reprint(locationId, orderId, document, requestedBy, now), now);
  }

  /**
   * Prints the receipt of one payment: what that guest paid for, where several guests paid an order
   * (KAN-469).
   *
   * @param locationId the location
   * @param orderId the order
   * @param paymentId the payment, which a till took
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NOT_FOUND} when the location has no such order or the order no
   *     such payment, and {@code NO_PRINTER_FOR_DOCUMENT} when none of its printers prints receipts
   */
  @Transactional
  public void printPaymentReceipt(UUID locationId, UUID orderId, UUID paymentId, UUID requestedBy) {
    find(locationId, orderId);
    if (orders.tillMoney(orderId).flatMap(money -> money.paid(paymentId)).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "Payment not found");
    }
    requirePrinterFor(PrintDocument.CUSTOMER_RECEIPT, locationId);
    Instant now = clock.instant();
    scheduleReprint(
        PrintTask.paymentReceipt(locationId, orderId, paymentId, requestedBy, now), now);
  }

  /**
   * Prints one station's part of an order's kitchen ticket again (KAN-389). {@link StationTickets}
   * says on which printers.
   *
   * @param locationId the location
   * @param orderId the order
   * @param stationId the station
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NOT_FOUND} when the location has no such order, {@code
   *     STATION_NOT_ON_ORDER} when the station makes nothing of it, and {@code
   *     NO_PRINTER_FOR_DOCUMENT} when none of its printers prints kitchen tickets
   */
  @Transactional
  public void reprintStation(UUID locationId, UUID orderId, UUID stationId, UUID requestedBy) {
    OrderView order = find(locationId, orderId);
    if (order.lines().stream()
        .noneMatch(line -> line.station().filter(one -> one.id().equals(stationId)).isPresent())) {
      throw new DomainException(
          OrderErrorCode.STATION_NOT_ON_ORDER, "This station makes nothing of the order");
    }
    requirePrinterFor(PrintDocument.KITCHEN_TICKET, locationId);
    Instant now = clock.instant();
    scheduleReprint(
        PrintTask.reprintStation(locationId, orderId, stationId, requestedBy, now), now);
  }

  private OrderView find(UUID locationId, UUID orderId) {
    return orders
        .find(orderId)
        .filter(order -> order.locationId().equals(locationId))
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "Order not found"));
  }

  private void scheduleReprint(PrintTask task, Instant now) {
    schedule(
        "reprint:%s:%s:%s".formatted(task.orderId(), task.document(), UUID.randomUUID()),
        task,
        now);
    events.publishEvent(
        new AuditEvent(
            "ORDER_REPRINT_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            task.requestedBy(),
            "order",
            task.orderId().toString()));
  }

  /**
   * Prints what a drawer session came to on the location's receipt printers (KAN-377).
   *
   * @param locationId the location
   * @param sessionId the drawer session, which the caller may read
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NO_PRINTER_FOR_DOCUMENT} when the location has no receipt
   *     printer in use
   */
  @Transactional
  public void printDrawerReport(UUID locationId, UUID sessionId, UUID requestedBy) {
    requirePrinterFor(PrintDocument.DRAWER_REPORT, locationId);
    Instant now = clock.instant();
    schedule(
        "drawer-report:%s:%s".formatted(sessionId, UUID.randomUUID()),
        PrintTask.drawerReport(locationId, sessionId, requestedBy, now),
        now);
  }

  /**
   * Prints what a location sold on one day on its receipt printers (KAN-496).
   *
   * @param locationId the location
   * @param day the day, or null for today
   * @param person only what this staff member sold, or null for everyone's sales
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NO_PRINTER_FOR_DOCUMENT} when the location has no receipt
   *     printer in use
   */
  @Transactional
  public void printDaySales(
      UUID locationId, @Nullable LocalDate day, @Nullable UUID person, UUID requestedBy) {
    requirePrinterFor(PrintDocument.DAY_SALES, locationId);
    Instant now = clock.instant();
    schedule(
        "day-sales:%s".formatted(UUID.randomUUID()),
        PrintTask.daySales(locationId, day, person, requestedBy, now),
        now);
  }

  /**
   * Prints the slip of a gift card on the location's receipt printers (KAN-500).
   *
   * @param locationId the location
   * @param giftCardId the card
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NO_PRINTER_FOR_DOCUMENT} when the location has no receipt
   *     printer in use
   */
  @Transactional
  public void printGiftCard(UUID locationId, UUID giftCardId, UUID requestedBy) {
    requirePrinterFor(PrintDocument.GIFT_CARD, locationId);
    Instant now = clock.instant();
    schedule(
        "gift-card:%s:%s".formatted(giftCardId, UUID.randomUUID()),
        PrintTask.giftCard(locationId, giftCardId, requestedBy, now),
        now);
  }

  /**
   * Opens the drawer of a till where cash goes in or out, at locations where it is plugged into a
   * printer.
   *
   * @param event the drawer
   */
  @EventListener
  public void onCashDrawerUsed(CashDrawerUsed event) {
    Instant now = clock.instant();
    printers.findAllByLocationIdAndDrawerDeviceId(event.locationId(), event.deviceId()).stream()
        .filter(Printer::isClaimed)
        .forEach(printer ->
            schedule(
                "open-drawer:%s".formatted(UUID.randomUUID()),
                PrintTask.openDrawer(event.locationId(), printer.getId(), now),
                now));
  }

  /**
   * Prints a test page on one printer.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param requestedBy the manager who asks
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer
   */
  @Transactional
  public void testPrint(UUID locationId, UUID printerId, UUID requestedBy) {
    Printer printer =
        printers
            .findByIdAndLocationId(printerId, locationId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "Printer not found"));
    if (!printer.isClaimed()) {
      throw new DomainException(
          PrintingErrorCode.PRINTER_NOT_CLAIMED,
          "Enter the code the printer printed before printing a test page.");
    }
    Instant now = clock.instant();
    schedule(
        "test:%s:%s".formatted(printerId, UUID.randomUUID()),
        PrintTask.test(locationId, printerId, requestedBy, now),
        now);
    events.publishEvent(
        new AuditEvent(
            "PRINTER_TEST_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            requestedBy,
            "printer",
            printerId.toString()));
  }

  /**
   * Prints a new claim code on a printer that has not been claimed (KAN-269). The code is made when
   * the task runs, so it is never stored anywhere but on the printer's paper.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param requestedBy the manager
   */
  @Transactional
  public void printClaimCode(UUID locationId, UUID printerId, UUID requestedBy) {
    Instant now = clock.instant();
    schedule(
        "claim:%s:%s".formatted(printerId, UUID.randomUUID()),
        PrintTask.claimCode(locationId, printerId, requestedBy, now),
        now);
  }

  private void requirePrinterFor(PrintDocument document, UUID locationId) {
    if (!hasPrinterFor(document, locationId)) {
      throw new DomainException(
          PrintingErrorCode.NO_PRINTER_FOR_DOCUMENT,
          "This location has no %s printer in use."
              .formatted(document == PrintDocument.KITCHEN_TICKET ? "kitchen" : "receipt"));
    }
  }

  private boolean hasPrinterFor(PrintDocument document, UUID locationId) {
    return !PrintRouting.printersFor(document, printers.findAllByLocationId(locationId)).isEmpty();
  }

  private boolean awaitsCardPayment(UUID orderId) {
    return orders
        .find(orderId)
        .map(order -> order.payment() == OrderView.Payment.AWAITING_CARD_PAYMENT)
        .orElse(false);
  }

  private void printAutomatically(UUID locationId, UUID orderId, AutoPrint when) {
    if (settings.current(locationId).autoPrint() == when && !isPrintedElsewhere(orderId)) {
      // One task per order: a repeated event finds the task already there and adds nothing.
      Instant at = kitchenTime(orderId);
      schedule(automaticId(orderId), PrintTask.automatic(locationId, orderId, at), at);
    }
  }

  /** Another till has its own printers, which print its orders already (KAN-436). */
  private boolean isPrintedElsewhere(UUID orderId) {
    return orders.find(orderId).filter(order -> order.source().isPrintedThere()).isPresent();
  }

  /** Moves an order's planned ticket to its kitchen time; one that printed or never will stays. */
  private void moveTicket(UUID locationId, UUID orderId) {
    Instant at = kitchenTime(orderId);
    scheduler.tryReschedule(
        PrintTask.TASK.instanceId(automaticId(orderId)),
        at,
        PrintTask.automatic(locationId, orderId, at));
  }

  /** When an order's ticket prints: when the kitchen has to start a later order, otherwise now. */
  private Instant kitchenTime(UUID orderId) {
    Instant now = clock.instant();
    return orders.find(orderId).flatMap(OrderView::kitchenAt).filter(now::isBefore).orElse(now);
  }

  private static String automaticId(UUID orderId) {
    return "auto:%s".formatted(orderId);
  }

  private void schedule(String instanceId, PrintTask task, Instant at) {
    scheduler.scheduleIfNotExists(PrintTask.TASK.instance(instanceId).data(task).scheduledTo(at));
  }
}

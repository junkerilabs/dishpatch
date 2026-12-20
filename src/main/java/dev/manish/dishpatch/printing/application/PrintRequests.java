package dev.manish.dishpatch.printing.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asks for printing (KAN-141). Each request becomes a print task scheduled in the caller's
 * transaction (ADR 0013), so a rolled-back order prints nothing, and the slow work of talking to
 * printers runs after the commit, away from the request.
 */
public class PrintRequests {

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
   * Prints a new order at locations that print on placement.
   *
   * @param event the new order
   */
  @EventListener
  public void onOrderPlaced(OrderPlaced event) {
    printAutomatically(event.locationId(), event.orderId(), AutoPrint.ON_PLACED);
  }

  /**
   * Prints an order when staff accept it, at locations that print on acceptance.
   *
   * @param event the status change
   */
  @EventListener
  public void onOrderStatusChanged(OrderStatusChanged event) {
    if (event.to() == OrderStatus.CONFIRMED) {
      printAutomatically(event.locationId(), event.orderId(), AutoPrint.ON_ACCEPTED);
    }
  }

  /**
   * Prints one document of an order again on the location's printers.
   *
   * @param locationId the location
   * @param orderId the order
   * @param document the document
   * @param requestedBy the staff member who asks
   * @throws DomainException {@code NOT_FOUND} when the location has no such order
   */
  @Transactional
  public void reprint(UUID locationId, UUID orderId, PrintDocument document, UUID requestedBy) {
    if (document == null || document == PrintDocument.TEST_PAGE) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED,
          "document must be KITCHEN_TICKET or CUSTOMER_RECEIPT.");
    }
    boolean atLocation =
        orders.find(orderId).filter(order -> order.locationId().equals(locationId)).isPresent();
    if (!atLocation) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "Order not found");
    }
    Instant now = clock.instant();
    schedule(
        "reprint:%s:%s:%d".formatted(orderId, document, now.toEpochMilli()),
        PrintTask.reprint(locationId, orderId, document, requestedBy),
        now);
    events.publishEvent(
        new AuditEvent(
            "ORDER_REPRINT_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            requestedBy,
            "order",
            orderId.toString()));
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
    if (printers.findByIdAndLocationId(printerId, locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "Printer not found");
    }
    Instant now = clock.instant();
    schedule(
        "test:%s:%d".formatted(printerId, now.toEpochMilli()),
        PrintTask.test(locationId, printerId, requestedBy),
        now);
    events.publishEvent(
        new AuditEvent(
            "PRINTER_TEST_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            requestedBy,
            "printer",
            printerId.toString()));
  }

  private void printAutomatically(UUID locationId, UUID orderId, AutoPrint when) {
    if (settings.current(locationId).autoPrint() == when) {
      // One task per order: a repeated event finds the task already there and adds nothing.
      schedule("auto:" + orderId, PrintTask.automatic(locationId, orderId), clock.instant());
    }
  }

  private void schedule(String instanceId, PrintTask task, Instant at) {
    scheduler.scheduleIfNotExists(PrintTask.TASK.instance(instanceId).data(task).scheduledTo(at));
  }
}

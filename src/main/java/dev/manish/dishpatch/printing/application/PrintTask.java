package dev.manish.dishpatch.printing.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintReason;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The data of a print task: ids only, so no order details land in {@code scheduled_tasks}.
 *
 * @param reason why the task prints
 * @param locationId the location whose printers print
 * @param orderId the order to print; {@code null} for a page about no order
 * @param document the one document to reprint; {@code null} for automatic printing, which prints
 *     every document the location's settings ask for
 * @param printerId the one printer that acts, for a test page, a claim code or a drawer to open;
 *     {@code null} otherwise
 * @param requestedBy the staff member who asked; {@code null} for automatic printing
 * @param tenantId the tenant
 * @param requestId the request or event that asked, for the log lines
 * @param requestedAt when the task was asked for, or when an order for a later time is due in the
 *     kitchen (KAN-301), so a task that waited too long is recorded as expired instead of printing
 *     late (KAN-286); {@code null} on tasks stored before this field existed, which count as fresh
 *     so they drain
 * @param drawerSessionId the drawer session whose report to print (KAN-377); {@code null} otherwise
 * @param stationId the one station whose part to reprint (KAN-389); {@code null} otherwise
 * @param courseId the one course to print, which staff just sent (KAN-486); {@code null} otherwise,
 *     as on tasks stored before this field existed
 * @param paymentId the one payment whose guest gets a receipt (KAN-469); {@code null} otherwise
 * @param salesDay the day whose sales to print (KAN-496); {@code null} for the day it prints on,
 *     and for anything else
 * @param salesOf for a day's sales, the one staff member whose sales to print; {@code null} for
 *     everyone's
 * @param giftCardId the gift card whose slip to print (KAN-500); {@code null} otherwise
 */
public record PrintTask(
    PrintReason reason,
    UUID locationId,
    UUID orderId,
    PrintDocument document,
    UUID printerId,
    UUID requestedBy,
    UUID tenantId,
    String requestId,
    Instant requestedAt,
    UUID drawerSessionId,
    UUID stationId,
    UUID courseId,
    UUID paymentId,
    LocalDate salesDay,
    UUID salesOf,
    UUID giftCardId)
    implements TenantTaskData, RequestIdTaskData {

  /** A task about no day's sales and no gift card. */
  PrintTask(
      PrintReason reason,
      UUID locationId,
      UUID orderId,
      PrintDocument document,
      UUID printerId,
      UUID requestedBy,
      UUID tenantId,
      String requestId,
      Instant requestedAt,
      UUID drawerSessionId,
      UUID stationId,
      UUID courseId,
      UUID paymentId) {
    this(
        reason,
        locationId,
        orderId,
        document,
        printerId,
        requestedBy,
        tenantId,
        requestId,
        requestedAt,
        drawerSessionId,
        stationId,
        courseId,
        paymentId,
        null,
        null,
        null);
  }

  /** A task about no drawer session, no one station and no one payment. */
  PrintTask(
      PrintReason reason,
      UUID locationId,
      UUID orderId,
      PrintDocument document,
      UUID printerId,
      UUID requestedBy,
      UUID tenantId,
      String requestId,
      Instant requestedAt) {
    this(
        reason,
        locationId,
        orderId,
        document,
        printerId,
        requestedBy,
        tenantId,
        requestId,
        requestedAt,
        null,
        null,
        null,
        null);
  }

  /** The db-scheduler task that runs print tasks. */
  public static final TaskDescriptor<PrintTask> TASK =
      TaskDescriptor.of("printing-print", PrintTask.class);

  static PrintTask automatic(UUID locationId, UUID orderId, Instant requestedAt) {
    return new PrintTask(
        PrintReason.AUTOMATIC,
        locationId,
        orderId,
        null,
        null,
        null,
        currentTenant(),
        currentRequest(),
        requestedAt);
  }

  static PrintTask reprint(
      UUID locationId,
      UUID orderId,
      PrintDocument document,
      UUID requestedBy,
      Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        orderId,
        document,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt);
  }

  /** Prints one station's part of an order again (KAN-389). */
  static PrintTask reprintStation(
      UUID locationId, UUID orderId, UUID stationId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        orderId,
        PrintDocument.KITCHEN_TICKET,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt,
        null,
        stationId,
        null,
        null);
  }

  /** Prints the dishes of a course that staff just gave to the kitchen (KAN-486). */
  static PrintTask course(
      UUID locationId, UUID orderId, UUID courseId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        orderId,
        PrintDocument.KITCHEN_TICKET,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt,
        null,
        null,
        courseId,
        null);
  }

  /** Prints the receipt of one payment of several (KAN-469). */
  static PrintTask paymentReceipt(
      UUID locationId, UUID orderId, UUID paymentId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        orderId,
        PrintDocument.CUSTOMER_RECEIPT,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt,
        null,
        null,
        null,
        paymentId);
  }

  static PrintTask test(UUID locationId, UUID printerId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.TEST,
        locationId,
        null,
        PrintDocument.TEST_PAGE,
        printerId,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt);
  }

  /**
   * Prints a new claim code on a printer that has not been claimed yet (KAN-269).
   *
   * @param locationId the location
   * @param printerId the printer
   * @param requestedBy the manager who added the printer or asked for a new code
   * @param requestedAt when it was asked for
   * @return the task
   */
  static PrintTask claimCode(
      UUID locationId, UUID printerId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.CLAIM_CODE,
        locationId,
        null,
        null,
        printerId,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt);
  }

  static PrintTask drawerReport(
      UUID locationId, UUID drawerSessionId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        null,
        PrintDocument.DRAWER_REPORT,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt,
        drawerSessionId,
        null,
        null,
        null);
  }

  /**
   * Prints what a location sold on one day (KAN-496).
   *
   * @param locationId the location
   * @param day the day
   * @param person the one staff member whose sales to print, or null for everyone's
   * @param requestedBy the staff member who asks
   * @param requestedAt when it was asked for
   * @return the task
   */
  static PrintTask daySales(
      UUID locationId, LocalDate day, UUID person, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        null,
        PrintDocument.DAY_SALES,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt,
        null,
        null,
        null,
        null,
        day,
        person,
        null);
  }

  /** Prints the slip of a gift card (KAN-500). The card's code stays out of the task. */
  static PrintTask giftCard(
      UUID locationId, UUID giftCardId, UUID requestedBy, Instant requestedAt) {
    return new PrintTask(
        PrintReason.REPRINT,
        locationId,
        null,
        PrintDocument.GIFT_CARD,
        null,
        requestedBy,
        currentTenant(),
        currentRequest(),
        requestedAt,
        null,
        null,
        null,
        null,
        null,
        null,
        giftCardId);
  }

  static PrintTask openDrawer(UUID locationId, UUID printerId, Instant requestedAt) {
    return new PrintTask(
        PrintReason.OPEN_DRAWER,
        locationId,
        null,
        null,
        printerId,
        null,
        currentTenant(),
        currentRequest(),
        requestedAt);
  }

  private static UUID currentTenant() {
    return TenantTaskData.currentTenantId();
  }

  private static String currentRequest() {
    return RequestIdTaskData.currentRequestId();
  }
}

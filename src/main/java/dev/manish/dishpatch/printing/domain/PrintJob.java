package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One document sent to one printer and how it ended (KAN-141), or one that no printer of the
 * location prints (KAN-290). The printer's name is copied, so the history still reads after the
 * printer is removed.
 */
@Entity
@Table(name = "print_jobs")
public class PrintJob extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private UUID orderId;

  // Both empty for a document no printer of the location prints (KAN-290).
  @Column(updatable = false)
  private UUID printerId;

  @Column(updatable = false)
  private String printerName;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PrintDocument document;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PrintReason reason;

  @Column(updatable = false)
  private UUID requestedBy;

  // KAN-271: the task that sent this copy and which copy it was, so a retried task resumes where it
  // stopped. Empty until the copy has finished sending.
  @Column(updatable = false)
  private String taskId;

  @Column(updatable = false)
  private Integer copyNumber;

  // KAN-389: the stations whose part of the order it is; empty for a whole order.
  @Column(updatable = false)
  private String stationNames;

  @Enumerated(EnumType.STRING)
  private PrintOutcome outcome;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PrintJob() {}

  /**
   * A copy about to be sent, saved before sending so that a retried task knows about it (KAN-271).
   * Once saved, its id is the ticket id the printer sees, so sending it again prints nothing twice.
   *
   * @param taskId the print task sending it
   * @param copyNumber which copy of this document on this printer, from 1
   * @param orderId the order printed, or {@code null} for a test page
   * @param printer the printer it went to
   * @param document what was printed
   * @param reason why
   * @param requestedBy the staff member who asked, or {@code null} for automatic printing
   */
  public PrintJob(
      String taskId,
      int copyNumber,
      UUID orderId,
      Printer printer,
      PrintDocument document,
      PrintReason reason,
      UUID requestedBy) {
    if ((orderId == null) != (document == PrintDocument.TEST_PAGE)) {
      throw new IllegalArgumentException("Only a test page is printed without an order");
    }
    this.locationId = printer.getLocationId();
    this.orderId = orderId;
    this.printerId = printer.getId();
    this.printerName = printer.getName();
    this.document = Objects.requireNonNull(document, "document");
    this.reason = Objects.requireNonNull(reason, "reason");
    this.requestedBy = requestedBy;
    this.taskId = Objects.requireNonNull(taskId, "taskId");
    if (copyNumber < 1) {
      throw new IllegalArgumentException("copyNumber starts at 1");
    }
    this.copyNumber = copyNumber;
  }

  /**
   * An order document that goes to no printer, because none of the location's printers prints its
   * kind (KAN-290). It is finished from the start.
   *
   * @param taskId the print task
   * @param locationId the location
   * @param orderId the order
   * @param document what should have printed
   * @param reason why
   * @param requestedBy the staff member who asked, or {@code null} for automatic printing
   * @return the job
   */
  public static PrintJob withoutPrinter(
      String taskId,
      UUID locationId,
      UUID orderId,
      PrintDocument document,
      PrintReason reason,
      UUID requestedBy) {
    PrintJob job = new PrintJob();
    job.taskId = Objects.requireNonNull(taskId, "taskId");
    job.copyNumber = 1;
    job.locationId = Objects.requireNonNull(locationId, "locationId");
    job.orderId = Objects.requireNonNull(orderId, "orderId");
    job.document = Objects.requireNonNull(document, "document");
    job.reason = Objects.requireNonNull(reason, "reason");
    job.requestedBy = requestedBy;
    job.outcome = PrintOutcome.NOT_RECEIVED;
    return job;
  }

  /**
   * Says that the job is a part of the order, before it is first saved (KAN-389).
   *
   * @param names the stations it is for, such as "Grill, Fryer"
   * @return this job
   */
  public PrintJob forStations(String names) {
    this.stationNames = Objects.requireNonNull(names, "names");
    return this;
  }

  /**
   * Records how the copy ended.
   *
   * @param ended the outcome
   */
  public void finish(PrintOutcome ended) {
    this.outcome = Objects.requireNonNull(ended, "outcome");
  }

  /**
   * Whether the copy finished sending; an unfinished one is sent again when its task is retried.
   *
   * @return whether it has an outcome
   */
  public boolean isFinished() {
    return outcome != null;
  }

  /** The location of the printer. */
  public UUID getLocationId() {
    return locationId;
  }

  /** The order printed; empty for a test page. */
  public Optional<UUID> getOrderId() {
    return Optional.ofNullable(orderId);
  }

  /** The printer the job went to; empty when no printer prints the document. */
  public Optional<UUID> getPrinterId() {
    return Optional.ofNullable(printerId);
  }

  /** The printer's name when the job ran; empty when no printer prints the document. */
  public Optional<String> getPrinterName() {
    return Optional.ofNullable(printerName);
  }

  /** The stations whose part of the order was printed; empty for a whole order. */
  public Optional<String> getStationNames() {
    return Optional.ofNullable(stationNames);
  }

  /** What was printed. */
  public PrintDocument getDocument() {
    return document;
  }

  /** Why it was printed. */
  public PrintReason getReason() {
    return reason;
  }

  /** Who asked; empty for automatic printing. */
  public Optional<UUID> getRequestedBy() {
    return Optional.ofNullable(requestedBy);
  }

  /** How the job ended; empty while it is being sent. */
  public Optional<PrintOutcome> getOutcome() {
    return Optional.ofNullable(outcome);
  }
}

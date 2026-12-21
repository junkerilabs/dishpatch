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
 * One document sent to one printer and how it ended (KAN-141). The printer's name is copied, so the
 * history still reads after the printer is removed.
 */
@Entity
@Table(name = "print_jobs")
public class PrintJob extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID printerId;

  @Column(nullable = false, updatable = false)
  private String printerName;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PrintDocument document;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PrintReason reason;

  @Column(updatable = false)
  private UUID requestedBy;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PrintOutcome outcome;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PrintJob() {}

  /**
   * A job that has ended.
   *
   * @param orderId the order printed, or {@code null} for a test page
   * @param printer the printer it went to
   * @param document what was printed
   * @param reason why
   * @param requestedBy the staff member who asked, or {@code null} for automatic printing
   * @param outcome how it ended
   */
  public PrintJob(
      UUID orderId,
      Printer printer,
      PrintDocument document,
      PrintReason reason,
      UUID requestedBy,
      PrintOutcome outcome) {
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
    this.outcome = Objects.requireNonNull(outcome, "outcome");
  }

  /** The location of the printer. */
  public UUID getLocationId() {
    return locationId;
  }

  /** The order printed; empty for a test page. */
  public Optional<UUID> getOrderId() {
    return Optional.ofNullable(orderId);
  }

  /** The printer the job went to. */
  public UUID getPrinterId() {
    return printerId;
  }

  /** The printer's name when the job ran. */
  public String getPrinterName() {
    return printerName;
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

  /** How the job ended. */
  public PrintOutcome getOutcome() {
    return outcome;
  }
}

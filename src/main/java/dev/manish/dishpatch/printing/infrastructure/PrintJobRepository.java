package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** The current tenant's print jobs. */
public interface PrintJobRepository extends Repository<PrintJob, UUID> {

  /**
   * Saves a job.
   *
   * @param job the job
   * @return the saved job
   */
  PrintJob save(PrintJob job);

  /**
   * An order's finished jobs at a location; a copy still being sent is left out (KAN-271).
   *
   * @param locationId the location
   * @param orderId the order
   * @param pageable the page and its order
   * @return the page
   */
  Page<PrintJob> findByLocationIdAndOrderIdAndOutcomeIsNotNull(
      UUID locationId, UUID orderId, Pageable pageable);

  /**
   * The job for one copy a task sends, if the task recorded it before (KAN-271).
   *
   * @param taskId the print task
   * @param printerId the printer
   * @param document what is printed
   * @param copyNumber which copy, from 1
   * @return the job, if any
   */
  Optional<PrintJob> findByTaskIdAndPrinterIdAndDocumentAndCopyNumber(
      String taskId, UUID printerId, PrintDocument document, int copyNumber);

  /**
   * Whether a task already recorded that no printer prints a document (KAN-290).
   *
   * @param taskId the print task
   * @param document the document
   * @return whether it did
   */
  boolean existsByTaskIdAndDocumentAndPrinterIdIsNull(String taskId, PrintDocument document);

  /**
   * Whether any copy a task sent ended in one of some ways.
   *
   * @param taskId the print task
   * @param outcomes the ways
   * @return whether one did
   */
  boolean existsByTaskIdAndOutcomeIn(String taskId, Collection<PrintOutcome> outcomes);
}

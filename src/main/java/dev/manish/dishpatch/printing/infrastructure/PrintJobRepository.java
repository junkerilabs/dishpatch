package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.domain.PrintReason;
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
   * An order's jobs at a location.
   *
   * @param locationId the location
   * @param orderId the order
   * @param pageable the page and its order
   * @return the page
   */
  Page<PrintJob> findByLocationIdAndOrderId(UUID locationId, UUID orderId, Pageable pageable);

  /**
   * Whether an order was already printed for this reason, so a repeated event prints it once.
   *
   * @param orderId the order
   * @param reason why it was printed
   * @return true when a job exists
   */
  boolean existsByOrderIdAndReason(UUID orderId, PrintReason reason);
}

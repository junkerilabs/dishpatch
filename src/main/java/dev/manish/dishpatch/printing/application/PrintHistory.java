package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads what printed (KAN-141). */
@Service
public class PrintHistory {

  private final PrintJobRepository jobs;

  /**
   * Creates the service.
   *
   * @param jobs the print job history
   */
  public PrintHistory(PrintJobRepository jobs) {
    this.jobs = jobs;
  }

  /**
   * An order's print jobs at a location. An unknown order has none.
   *
   * @param locationId the location
   * @param orderId the order
   * @param pageable the page and its order
   * @return the page
   */
  @Transactional(readOnly = true)
  public Page<PrintJob> forOrder(UUID locationId, UUID orderId, Pageable pageable) {
    return jobs.findByLocationIdAndOrderIdAndOutcomeIsNotNull(locationId, orderId, pageable);
  }
}

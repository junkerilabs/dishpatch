package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's printers. */
public interface PrinterRepository extends Repository<Printer, UUID> {

  /**
   * Saves a printer and writes it at once, so a duplicate CPU id or a missing location is found
   * here rather than at commit.
   *
   * @param printer the printer
   * @return the saved printer
   */
  Printer saveAndFlush(Printer printer);

  /**
   * Pages a location's printers.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of printers
   */
  Page<Printer> findByLocationId(UUID locationId, Pageable pageable);

  /**
   * A location's claimed printers, for sending an order to each (KAN-269).
   *
   * @param locationId the location
   * @return the printers
   */
  @BoundedResult("one location's printers, a few at a counter and in a kitchen")
  List<Printer> findAllByLocationIdAndClaimedAtIsNotNull(UUID locationId);

  /**
   * Reads one of a location's printers.
   *
   * @param id the printer id
   * @param locationId the location it must belong to
   * @return the printer, or empty if the location has no such printer
   */
  Optional<Printer> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * Removes a printer.
   *
   * @param printer the printer
   */
  void delete(Printer printer);
}

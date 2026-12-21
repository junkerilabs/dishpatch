package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The current tenant's printers at each location, with whether each is online (KAN-139). */
@Service
public class Printers {

  private static final String CPU_ID_TAKEN = "uq_printers_cpu_id";

  private final PrinterRepository printers;
  private final Locations locations;
  private final PrintingSettings settings;
  private final Clock clock;

  /** Creates the service with the system clock. */
  @Autowired
  Printers(PrinterRepository printers, Locations locations, PrintingSettings settings) {
    this(printers, locations, settings, Clock.systemUTC());
  }

  /** Creates the service with a clock that tests control. */
  Printers(
      PrinterRepository printers, Locations locations, PrintingSettings settings, Clock clock) {
    this.printers = printers;
    this.locations = locations;
    this.settings = settings;
    this.clock = clock;
  }

  /**
   * A printer and whether it is online now.
   *
   * @param printer the printer
   * @param online whether it was heard from within the offline threshold
   */
  public record PrinterStatus(Printer printer, boolean online) {}

  /**
   * Pages a location's printers.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of printers with their status
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location
   */
  @Transactional(readOnly = true)
  public Page<PrinterStatus> list(UUID locationId, Pageable pageable) {
    requireLocation(locationId);
    return printers.findByLocationId(locationId, pageable).map(this::status);
  }

  /**
   * Reads one of a location's printers.
   *
   * @param locationId the location
   * @param printerId the printer
   * @return the printer with its status
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location or the
   *     location has no such printer
   */
  @Transactional(readOnly = true)
  public PrinterStatus get(UUID locationId, UUID printerId) {
    return status(find(locationId, printerId));
  }

  /**
   * Adds a printer to a location. It shows as offline until its first message arrives.
   *
   * @param locationId the location
   * @param cpuId the CPU id from the printer's self-test page
   * @param name what staff call it
   * @param role what it prints
   * @return the new printer with its status
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location, {@code
   *     VALIDATION_FAILED} when a detail is malformed, and {@code PRINTER_ALREADY_ADDED} when a
   *     printer with this CPU id exists anywhere
   */
  @Transactional
  public PrinterStatus add(UUID locationId, String cpuId, String name, PrinterRole role) {
    requireLocation(locationId);
    try {
      return status(printers.saveAndFlush(new Printer(locationId, cpuId, name, role)));
    } catch (DataIntegrityViolationException e) {
      if (e.getCause() instanceof ConstraintViolationException violation
          && CPU_ID_TAKEN.equals(violation.getConstraintName())) {
        throw new DomainException(
            PrintingErrorCode.PRINTER_ALREADY_ADDED,
            "A printer with this CPU id has already been added.");
      }
      throw e;
    }
  }

  /**
   * Removes a printer from a location.
   *
   * @param locationId the location
   * @param printerId the printer
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location or the
   *     location has no such printer
   */
  @Transactional
  public void remove(UUID locationId, UUID printerId) {
    printers.delete(find(locationId, printerId));
  }

  /** The active location's printer, or {@code NOT_FOUND}. */
  private Printer find(UUID locationId, UUID printerId) {
    requireLocation(locationId);
    return printers
        .findByIdAndLocationId(printerId, locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such printer."));
  }

  /** Refuses a location the tenant does not have or has archived. */
  private void requireLocation(UUID locationId) {
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location.");
    }
  }

  /** The printer with whether it is online now. */
  private PrinterStatus status(Printer printer) {
    return new PrinterStatus(printer, printer.isOnline(clock.instant(), settings.offlineAfter()));
  }
}

package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionTemplate;

/** The current tenant's printers at each location, with whether each is online (KAN-139). */
@Service
public class Printers {

  private static final String CPU_ID_ADDED = "uq_printers_tenant_id_cpu_id";
  private static final String CPU_ID_CLAIMED = "uq_printers_claimed_cpu_id";
  private static final String DRAWER_TILL = "fk_printers_tenant_id_drawer_device_id";
  private static final String AUDIT_TARGET = "printer";

  private final PrinterRepository printers;
  private final PrinterStations stations;
  private final Locations locations;
  private final PrintingSettings settings;
  private final PrintRequests requests;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate separately;
  private final Clock clock;
  private final PasswordEncoder passwordEncoder;

  /** Creates the service with the system clock. */
  @Autowired
  Printers(
      PrinterRepository printers,
      PrinterStations stations,
      Locations locations,
      PrintingSettings settings,
      PrintRequests requests,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactions,
      PasswordEncoder passwordEncoder) {
    this(
        printers,
        stations,
        locations,
        settings,
        requests,
        events,
        transactions,
        passwordEncoder,
        Clock.systemUTC());
  }

  /** Creates the service with a clock that tests control. */
  Printers(
      PrinterRepository printers,
      PrinterStations stations,
      Locations locations,
      PrintingSettings settings,
      PrintRequests requests,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactions,
      PasswordEncoder passwordEncoder,
      Clock clock) {
    this.printers = printers;
    this.stations = stations;
    this.locations = locations;
    this.settings = settings;
    this.requests = requests;
    this.events = events;
    this.separately = new TransactionTemplate(transactions);
    this.separately.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.clock = clock;
    this.passwordEncoder = passwordEncoder;
  }

  /**
   * A printer and whether it is online now.
   *
   * @param printer the printer
   * @param online whether it was heard from within the offline threshold
   * @param stationIds the kitchen stations it prints for, or none for whole orders (KAN-389)
   */
  public record PrinterStatus(Printer printer, boolean online, List<UUID> stationIds) {

    /** Copies the stations. */
    public PrinterStatus {
      stationIds = List.copyOf(stationIds);
    }

    /**
     * A printer without stations.
     *
     * @param printer the printer
     * @param online whether it was heard from within the offline threshold
     */
    public PrinterStatus(Printer printer, boolean online) {
      this(printer, online, List.of());
    }
  }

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
    Page<Printer> page = printers.findByLocationId(locationId, pageable);
    StationPrinters assigned = stations.of(locationId, page.getContent());
    return page.map(printer -> status(printer, assigned));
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
   * Adds a printer to a location, unclaimed, and has it print a claim code (KAN-269). Until someone
   * types that code in, the printer gets no jobs and shows no status, and adding it says nothing
   * about whether another restaurant has it.
   *
   * @param locationId the location
   * @param cpuId the CPU id from the printer's self-test page
   * @param name what staff call it
   * @param role what it prints
   * @param addedBy the manager adding it
   * @return the new printer with its status
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location, {@code
   *     VALIDATION_FAILED} when a detail is malformed, and {@code PRINTER_ALREADY_ADDED} when this
   *     restaurant already has a printer with this CPU id
   */
  @Transactional
  public PrinterStatus add(
      UUID locationId, String cpuId, String name, PrinterRole role, UUID addedBy) {
    requireLocation(locationId);
    Printer printer;
    try {
      printer = printers.saveAndFlush(new Printer(locationId, cpuId, name, role));
    } catch (DataIntegrityViolationException e) {
      if (violates(e, CPU_ID_ADDED)) {
        throw new DomainException(
            PrintingErrorCode.PRINTER_ALREADY_ADDED,
            "This restaurant has already added a printer with this CPU id.");
      }
      throw e;
    }
    requests.printClaimCode(locationId, printer.getId(), addedBy);
    audit("PRINTER_ADDED", AuditEvent.Outcome.SUCCESS, addedBy, printer.getId());
    return status(printer);
  }

  /**
   * Chooses the kitchen stations a printer prints for (KAN-389).
   *
   * @param locationId the location
   * @param printerId a kitchen printer
   * @param stationIds the stations, or none for whole orders
   * @param changedBy the manager
   * @return the printer with its status
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer, and {@code
   *     PRINTER_STATIONS_INVALID} when it prints receipts or the kitchen has no such station
   */
  @Transactional
  public PrinterStatus assignStations(
      UUID locationId, UUID printerId, Set<UUID> stationIds, UUID changedBy) {
    Printer printer = lock(locationId, printerId);
    stations.assign(printer, stationIds);
    audit("PRINTER_STATIONS_CHANGED", AuditEvent.Outcome.SUCCESS, changedBy, printerId);
    return status(printer);
  }

  /**
   * Prints a new claim code on an unclaimed printer, replacing the last one.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param requestedBy the manager
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer, and {@code
   *     PRINTER_ALREADY_CLAIMED} when it is claimed
   */
  @Transactional
  public void printNewClaimCode(UUID locationId, UUID printerId, UUID requestedBy) {
    Printer printer = find(locationId, printerId);
    if (printer.isClaimed()) {
      throw new DomainException(
          PrintingErrorCode.PRINTER_ALREADY_CLAIMED, "This printer has already been claimed.");
    }
    requests.printClaimCode(locationId, printerId, requestedBy);
    audit("PRINTER_CLAIM_CODE_REQUESTED", AuditEvent.Outcome.SUCCESS, requestedBy, printerId);
  }

  /**
   * Claims a printer with the code it printed. A wrong, expired or used-up code, and a printer
   * another restaurant has already claimed, all fail the same way, and each failure is audited.
   * Wrong codes are counted, so the transaction commits when the claim is refused.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param code the code typed in
   * @param claimedBy the manager
   * @return the claimed printer with its status
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer, {@code
   *     PRINTER_ALREADY_CLAIMED} when this restaurant already claimed it, and {@code
   *     PRINTER_CLAIM_CODE_REJECTED} when the claim fails
   */
  @Transactional(noRollbackFor = DomainException.class)
  public PrinterStatus claim(UUID locationId, UUID printerId, String code, UUID claimedBy) {
    // Locked, so parallel guesses are counted one after another and a new code can't overwrite a
    // claim that is being made.
    Printer printer = lock(locationId, printerId);
    if (printer.isClaimed()) {
      throw new DomainException(
          PrintingErrorCode.PRINTER_ALREADY_CLAIMED, "This printer has already been claimed.");
    }
    boolean claimed =
        printer.claim(hash -> code != null && passwordEncoder.matches(code, hash), clock.instant());
    if (claimed) {
      try {
        printers.saveAndFlush(printer);
        audit("PRINTER_CLAIMED", AuditEvent.Outcome.SUCCESS, claimedBy, printerId);
        return status(printer);
      } catch (DataIntegrityViolationException e) {
        if (!violates(e, CPU_ID_CLAIMED)) {
          throw e;
        }
        // Another restaurant claimed this CPU id first. The failed flush leaves nothing to save,
        // so this transaction rolls back and the failure is audited in a transaction of its own.
        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        separately.executeWithoutResult(ignored ->
            audit("PRINTER_CLAIM_FAILED", AuditEvent.Outcome.FAILURE, claimedBy, printerId));
        throw rejected();
      }
    }
    printers.saveAndFlush(printer);
    audit("PRINTER_CLAIM_FAILED", AuditEvent.Outcome.FAILURE, claimedBy, printerId);
    throw rejected();
  }

  /**
   * Says which till's cash drawer is plugged into a printer, which then opens it when cash goes in
   * or out there (KAN-377).
   *
   * @param locationId the location
   * @param printerId the printer
   * @param deviceId the paired till, or null when no drawer is plugged in
   * @param changedBy the manager
   * @return the printer with its status
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer, or the
   *     restaurant no such till
   */
  @Transactional
  public PrinterStatus connectDrawer(
      UUID locationId, UUID printerId, UUID deviceId, UUID changedBy) {
    Printer printer = find(locationId, printerId);
    printer.connectDrawer(deviceId);
    try {
      printers.saveAndFlush(printer);
    } catch (DataIntegrityViolationException e) {
      if (violates(e, DRAWER_TILL)) {
        throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such till.");
      }
      throw e;
    }
    audit("PRINTER_DRAWER_CHANGED", AuditEvent.Outcome.SUCCESS, changedBy, printerId);
    return status(printer);
  }

  private static DomainException rejected() {
    return new DomainException(
        PrintingErrorCode.PRINTER_CLAIM_CODE_REJECTED,
        "The code is wrong, has expired or has been tried too often. Print a new code and try"
            + " again.");
  }

  private static boolean violates(DataIntegrityViolationException e, String constraint) {
    return e.getCause() instanceof ConstraintViolationException violation
        && constraint.equals(violation.getConstraintName());
  }

  private void audit(String action, AuditEvent.Outcome outcome, UUID actor, UUID printerId) {
    events.publishEvent(new AuditEvent(action, outcome, actor, AUDIT_TARGET, printerId.toString()));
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
    audit("PRINTER_REMOVED", AuditEvent.Outcome.SUCCESS, null, printerId);
  }

  /** The active location's printer, held until the transaction ends, or {@code NOT_FOUND}. */
  private Printer lock(UUID locationId, UUID printerId) {
    requireLocation(locationId);
    return printers
        .lockByIdAndLocationId(printerId, locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such printer."));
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
    return status(printer, stations.of(printer.getLocationId(), List.of(printer)));
  }

  private PrinterStatus status(Printer printer, StationPrinters assigned) {
    return new PrinterStatus(
        printer,
        printer.isOnline(clock.instant(), settings.offlineAfter()),
        assigned.of(printer.getId()));
  }
}
